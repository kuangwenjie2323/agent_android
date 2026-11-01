package com.karewinkcloud.agentweb.client.data

import com.karewinkcloud.agentweb.client.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.TimeUnit

class RepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repo: HttpAgentRepository
    private lateinit var cacheDir: java.io.File
    private val control = "1234567890abcdef1234567890abcdef"
    @Before fun setup() {
        server = MockWebServer().apply { start() }
        repo = HttpAgentRepository(server.url("/").toString().trimEnd('/'), TokenProvider { "test-token" }, reconnectDelayMs = 0)
        cacheDir = java.nio.file.Files.createTempDirectory("agentweb-chat-cache").toFile()
    }
    @After fun cleanup() { server.shutdown(); cacheDir.deleteRecursively() }
    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status)
        .addHeader("Content-Type", "application/json").addHeader("X-AgentWeb-Protocol-Version", "1.0").setBody(body)
    private fun sse(body: String, run: String = control) = MockResponse().addHeader("Content-Type", "text/event-stream")
        .addHeader("X-Stream-Id", run).addHeader("X-Conversation-Id", "conversation").setBody(body)
    private fun text(seq: Int, content: String) = "id: $control:$seq\ndata: {\"type\":\"text\",\"seq\":$seq,\"content\":\"$content\"}\n\n"
    private fun done(seq: Int) = "id: $control:$seq\ndata: {\"type\":\"done\",\"seq\":$seq,\"conversationId\":\"conversation\"}\n\n"
    private fun next() = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
    private fun cachedRepo(token: String = "test-token") =
        HttpAgentRepository(server.url("/").toString().trimEnd('/'), TokenProvider { token }, reconnectDelayMs = 0, listCacheDir = cacheDir)
    private fun page(id: String, texts: List<String>) = buildJsonObject {
        put("conversation", buildJsonObject { put("id", id); put("title", "Chat") })
        putJsonArray("messages") { texts.forEach { text -> addJsonObject {
            put("id", text); put("role", "assistant")
            putJsonArray("blocks") { addJsonObject { put("type", "text"); put("content", text) } }
        } } }
        putJsonArray("queued") {}
        put("queuePaused", false)
        putJsonObject("messagePage") { put("olderCount", 0) }
    }.toString()

    @Test fun forkPostsExactRequestToEncodedPathAndReturnsAdvertisedRun() = runBlocking {
        server.enqueue(json("""{"conversation":{"id":"child","active":true},"variant":{"kind":"retry","parentConversation":{"id":"parent","title":"Parent"}},"run":{"id":"$control","status":"running","agent":"a","model":"m"},"streamUrl":"https://untrusted.invalid/stream","existing":false}""", 202))
        val request = ForkRequest("parent/one", ForkMode.RETRY, 42, ModelChoice("a", "m"))
        val result = repo.fork(request)
        assertEquals(control, result.run.id)
        assertNull(result.conversation.controlId)
        val sent = next()
        assertEquals("POST", sent.method)
        assertEquals("/api/chat/conversations/parent%2Fone/forks", sent.path)
        assertEquals(request.json(), wireJson.parseToJsonElement(sent.body.readUtf8()).jsonObject)
        assertEquals(1, server.requestCount)
    }
    @Test fun forkConflictKeepsServerCodeAndIsNotReplayed() = runBlocking {
        server.enqueue(json("""{"error":"Project required","code":"fork_project_required","retryable":false}""", 409))
        try { repo.fork(ForkRequest("parent", ForkMode.EDIT, 41, ModelChoice(), "edited")); fail("Expected conflict") }
        catch (e: ApiException) {
            assertEquals(409, e.status)
            assertEquals("fork_project_required", e.problem.code)
            assertEquals(false, e.problem.retryable)
        }
        assertEquals("POST", next().method)
        assertEquals(1, server.requestCount)
    }
    @Test fun droppedForkPostIsNeverAutomaticallyReplayed() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        try { repo.fork(ForkRequest("parent", ForkMode.RETRY, 42, ModelChoice())); fail("Expected IOException") }
        catch (_: java.io.IOException) { }
        assertEquals(1, server.requestCount)
    }

    @Test fun freshConnectionsClosesSocketsOffTheCallingThread() = runBlocking {
        // Closing TLS sockets writes to the network; doing that on the main thread killed build 420452.
        val caller = Thread.currentThread()
        var ranOn: Thread? = null
        val repository = HttpAgentRepository("https://example.invalid", TokenProvider { null },
            evictConnections = { ranOn = Thread.currentThread() })
        repository.freshConnections()
        assertNotNull(ranOn)
        assertNotSame(caller, ranOn)
    }

    @Test fun aWriteWhoseHandshakeIsCutOffIsSentOnceMore() = runBlocking {
        var attempts = 0
        val flaky = HttpAgentRepository.defaultClient().newBuilder().addInterceptor { chain ->
            if (++attempts == 1) throw javax.net.ssl.SSLHandshakeException("connection closed")
            chain.proceed(chain.request())
        }.build()
        val repo = HttpAgentRepository(server.url("/").toString().trimEnd('/'), TokenProvider { "test-token" }, flaky, reconnectDelayMs = 0)
        server.enqueue(json("""{"ok":true}"""))
        repo.updateConversation("chat", pinned = true)
        assertEquals(2, attempts)
        assertEquals("PATCH", next().method)
        assertEquals(1, server.requestCount)
    }
    @Test fun aWriteThatCannotConnectGivesUpAfterTwoMoreTries() = runBlocking {
        var attempts = 0
        val down = HttpAgentRepository.defaultClient().newBuilder().addInterceptor { _ ->
            attempts++; throw javax.net.ssl.SSLHandshakeException("connection closed")
        }.build()
        val repo = HttpAgentRepository(server.url("/").toString().trimEnd('/'), TokenProvider { "test-token" }, down, reconnectDelayMs = 0)
        try { repo.updateConversation("chat", archived = false); fail("Expected the handshake failure") }
        catch (_: javax.net.ssl.SSLHandshakeException) { }
        assertEquals(3, attempts)
        assertEquals(0, server.requestCount)
    }
    @Test fun pinAndArchiveRideTheSharedConnectionOtherWritesDoNot() = runBlocking {
        val https = HttpAgentRepository("https://agent.example", TokenProvider { "t" })
        val patch = https.javaClass.getDeclaredMethod("idempotent", okhttp3.Request::class.java).apply { isAccessible = true }
        val built = patch.invoke(https, okhttp3.Request.Builder().url("https://agent.example/api/x").build()) as okhttp3.Request
        assertNull(built.header("Connection"))  // HTTPS: may share the connection
        val local = HttpAgentRepository("http://127.0.0.1:18791", TokenProvider { "t" })
        val plain = patch.invoke(local, okhttp3.Request.Builder().url("http://127.0.0.1:18791/api/x").build()) as okhttp3.Request
        assertEquals("close", plain.header("Connection"))  // plain HTTP (the server closes every connection)
    }
    @Test fun aSearchSendsTheWordsEncodedAndReadsTheHits() = runBlocking {
        server.enqueue(json("""{"results":[{"conversationId":"trade","title":"Polymarket","date":"2026-10-18","match":"user","snippet":"止损 0.45","archived":true},{"title":"no id"}]}"""))
        val hits = repo.searchChats("止损 0.45")
        assertEquals("/api/chat/search?q=%E6%AD%A2%E6%8D%9F%200.45&limit=20", next().path)
        assertEquals(listOf(ChatHit("trade", "Polymarket", "2026-10-18", "user", "止损 0.45", true)), hits)
    }
    @Test fun onlyFailuresBeforeAnyByteWasSentCountAsNeverSent() {
        assertTrue(neverSent(javax.net.ssl.SSLHandshakeException("connection closed")))
        assertTrue(neverSent(java.net.ConnectException("Failed to connect")))
        assertTrue(neverSent(java.net.SocketTimeoutException("failed to connect to /1.2.3.4 (port 443) after 15000ms")))
        assertFalse(neverSent(java.net.SocketTimeoutException("timeout")))
        assertFalse(neverSent(java.io.IOException("unexpected end of stream")))
        assertFalse(neverSent(java.io.InterruptedIOException("canceled")))
    }

    @Test fun aFileIsReadWithWhatTheServerSaysAboutIt() = runBlocking {
        server.enqueue(MockResponse().addHeader("Content-Type", "text/plain; charset=utf-8").addHeader("X-AgentWeb-Protocol-Version", "1.0")
            .addHeader("AgentWeb-File-Kind", "text").addHeader("AgentWeb-File-Path", "/w/%E6%8A%A5%E5%91%8A%20v2.md")
            .addHeader("AgentWeb-File-Size", "4096").addHeader("AgentWeb-File-Modified", "1792244969000")
            .addHeader("AgentWeb-File-Truncated", "1").setBody("# 结果"))
        val file = repo.readFile("c/1", "docs/报告 v2.md")
        val sent = next()
        assertEquals("/api/chat/conversations/c%2F1/file", sent.requestUrl!!.encodedPath)
        assertEquals("docs/报告 v2.md", sent.requestUrl!!.queryParameter("path"))
        assertEquals(listOf("/w/报告 v2.md", "text", "text/plain", "# 结果"), listOf(file.path, file.kind, file.mime, file.text))
        assertEquals(Triple(4096L, 1792244969000L, true), Triple(file.size, file.modifiedAt, file.truncated))
        assertEquals("报告 v2.md", file.name)
    }
    @Test fun aChatIsDeletedByItsEncodedId() = runBlocking {
        server.enqueue(json("""{"ok":true}"""))
        repo.deleteConversation("c/1")
        val sent = next()
        assertEquals("DELETE" to "/api/chat/conversations/c%2F1", sent.method to sent.path)
    }
    @Test fun aRefusedFileKeepsTheServersReason() = runBlocking {
        server.enqueue(json("""{"error":"This file may hold passwords or keys, so it is not shown here.","code":"file_private","retryable":false}""", 403))
        try { repo.readFile("c1", "/home/me/.env"); fail("Expected refusal") }
        catch (e: ApiException) { assertEquals(403 to "file_private", e.status to e.problem.code) }
    }

    @Test fun onlyReadsToAnHttpsOriginShareAConnection() {
        assertTrue(reusesConnection("https://agent.example.com", read = true))
        assertFalse(reusesConnection("https://agent.example.com", read = false))
        // The AgentWeb server itself (LAN, adb reverse) speaks HTTP/1.0 and closes every connection.
        assertFalse(reusesConnection("http://192.168.1.5:18791", read = true))
    }
    @Test fun aPlainHttpOriginStillClosesEveryConnection() = runBlocking {
        server.enqueue(json("""{"messageId":null,"suggestions":[]}"""))
        repo.suggestions("c1")
        assertEquals("close", next().getHeader("Connection"))
        server.enqueue(json("""{"steered":true}""", 202))
        assertTrue(repo.steer("c1", control, "hi"))
        assertEquals("close", next().getHeader("Connection"))
    }

    @Test fun claudeSessionPagingEncodesOpaqueCursorAndProjectPath() = runBlocking {
        server.enqueue(json("""{"sessions":[{"id":"session","project":{"cwd":"/synthetic/项目","name":"项目"},"title":"你好","state":"maybe_active","provider":"deepseek","model":"deepseek-v4-pro"}],"nextCursor":"next"}"""))
        val page = repo.claudeSessions("page+one=", "/synthetic/项目")
        assertEquals("项目", page.sessions.single().projectName)
        assertTrue(page.sessions.single().maybeActive)
        assertEquals("deepseek", page.sessions.single().provider)
        val req = next()
        assertEquals("page+one=", req.requestUrl!!.queryParameter("cursor"))
        assertEquals("/synthetic/项目", req.requestUrl!!.queryParameter("project"))
        assertEquals("Bearer test-token", req.getHeader("Authorization"))
    }
    @Test fun claudeHistoryUsesExistingToolAndThinkingProjection() = runBlocking {
        server.enqueue(json("""{"session":{"id":"s","state":"idle"},"messages":[{"id":"entry","role":"assistant","blocks":[{"type":"thinking","content":"Collapsed"},{"type":"tool","id":"tool","name":"Read","result":"Done"},{"type":"text","content":"你好"}]}],"messagePage":{"olderCount":3,"nextCursor":"older"}}"""))
        val result = repo.claudeHistory("s")
        assertEquals(3, result.olderCount)
        assertEquals("你好", result.messages.single().text)
        assertEquals(StepStatus.COMPLETE, result.messages.single().blocks.filterIsInstance<ChatBlock.Tool>().single().status)
        assertEquals("/api/claude-sessions/s", next().path)
    }
    @Test fun claudeAdoptionConflictIsStructuredAndNotReplayed() = runBlocking {
        server.enqueue(json("""{"error":"Active on this PC","code":"claude_session_active","retryable":false}""", 409))
        try { repo.adoptClaudeSession("s"); fail("Expected activity conflict") }
        catch (e: ApiException) { assertEquals("claude_session_active", e.problem.code); assertEquals(false, e.problem.retryable) }
        assertEquals("POST", next().method)
        assertEquals(1, server.requestCount)
    }
    @Test fun claudeAdoptionReturnsExistingBindingAndUnknownStateIsConservative() = runBlocking {
        server.enqueue(json("""{"conversationId":"existing","existing":true}"""))
        assertEquals("existing", repo.adoptClaudeSession("s"))
        assertEquals("/api/claude-sessions/s/adopt", next().path)
        assertTrue(ClaudeSession.from(buildJsonObject { put("id", "s"); put("state", "future") }).maybeActive)
    }

    // Real phone regression (adb reverse): the first GET after a POST hit a stale
    // pooled connection and surfaced connection_lost. GETs now recover; POSTs never replay.
    @Test fun staleConnectionAfterPostIsRecoveredForGetOnly() = runBlocking {
        // The server closes the socket after answering the POST while the client pools it.
        server.enqueue(json("{\"id\":\"c1\",\"title\":\"New chat\"}", 201).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
        server.enqueue(json("{\"conversations\":[]}"))
        assertEquals("c1", repo.createConversation(ModelChoice("claude", "deepseek-flash")).id)
        assertEquals(emptyList<Conversation>(), repo.conversations())
        assertEquals("POST", next().method)
        assertEquals("GET", next().method)
    }
    @Test fun droppedPostIsNeverResent() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(json("{\"id\":\"c2\"}", 201))
        try { repo.createConversation(ModelChoice("claude", "deepseek-flash")); fail("Expected IOException") }
        catch (e: java.io.IOException) { }
        assertEquals(1, server.requestCount)
    }
    @Test fun everyRequestCarriesNegotiationClientAndToken() = runBlocking {
        server.enqueue(json("{\"agents\":[]}"))
        repo.agents()
        val req = next()
        assertEquals("1.0", req.getHeader("AgentWeb-Protocol-Min"))
        assertEquals("1.0", req.getHeader("AgentWeb-Protocol-Max"))
        assertEquals("android/${com.karewinkcloud.agentweb.client.BuildConfig.VERSION_NAME}", req.getHeader("AgentWeb-Client"))
        assertEquals("Bearer test-token", req.getHeader("Authorization"))
        assertEquals("close", req.getHeader("Connection"))
    }
    @Test fun protocolRejectionsFromGoldenFixtureAreActionable() = runBlocking {
        val rows = fixture("f-30/http.jsonl").lineSequence().filter(String::isNotBlank).map { wireJson.parseToJsonElement(it).jsonObject }
        val rejected = rows.filter { it.obj("response")?.long("status") in listOf(400L, 409L) }.toList()
        assertEquals(3, rejected.size)
        for (row in rejected) {
            val response = row.obj("response")!!
            server.enqueue(json(response["body"].toString(), response.long("status")!!.toInt()))
            try { repo.agents(); fail("Expected negotiated rejection") } catch (e: ApiException) {
                assertTrue(e.problem.message.contains("protocol"))
                assertEquals(false, e.problem.retryable)
            }
        }
        assertEquals(3, server.requestCount)
    }
    @Test fun eofReattachesWithLastEventIdAndNeverRepeatsPost() = runBlocking {
        server.enqueue(sse(text(1, "你")))
        server.enqueue(sse(text(1, "你") + text(2, "好") + done(3)))
        val snapshots = repo.follow("conversation", control, SendRequest("conversation", "hello", ModelChoice("agent", "model"), control)).toList()
        assertEquals("你好", snapshots.last().turn.text)
        assertTrue(snapshots.last().turn.done)
        assertTrue(snapshots.any { it.connection == Connection.RECONNECTING })
        val post = next()
        assertEquals("POST", post.method)
        assertEquals("1", post.getHeader("AgentWeb-Coalesce"))
        val resumed = next()
        assertEquals("GET", resumed.method)
        assertEquals("/api/chat/stream/conversation", resumed.path)
        assertEquals("$control:1", resumed.getHeader("Last-Event-ID"))
        assertEquals("1", resumed.getHeader("AgentWeb-Coalesce"))
        assertEquals(2, server.requestCount)
    }
    @Test fun aMergedReplayEventResumesAfterItsThroughSequence() = runBlocking {
        server.enqueue(sse("id: $control:1\ndata: {\"type\":\"text\",\"seq\":1,\"content\":\"Hello world\",\"through\":3}\n\n"))
        server.enqueue(sse(done(4)))
        val last = repo.follow("conversation", control).toList().last()
        assertEquals("Hello world", last.turn.text)
        assertEquals(4L, last.turn.lastSequence)
        assertEquals("GET", next().method)
        val resumed = next()
        assertEquals("GET", resumed.method)
        assertEquals("$control:3", resumed.getHeader("Last-Event-ID"))
    }
    @Test fun aMessageWhoseHandshakeBrokeIsSentAgainButOnlyThen() = runBlocking {
        var posts = 0
        val flaky = HttpAgentRepository.defaultClient().newBuilder().addInterceptor { chain ->
            if (chain.request().method == "POST" && ++posts == 1) throw javax.net.ssl.SSLHandshakeException("connection closed")
            chain.proceed(chain.request())
        }.build()
        val repo = HttpAgentRepository(server.url("/").toString().trimEnd('/'), TokenProvider { "test-token" }, flaky, reconnectDelayMs = 0)
        server.enqueue(sse(text(1, "hi") + done(2)))
        val last = repo.follow("conversation", control, SendRequest("conversation", "hello", ModelChoice("agent", "model"), control)).toList().last()
        assertEquals("hi", last.turn.text)
        assertEquals(2, posts)  // the first never left the phone
        assertEquals("POST", next().method)
        assertEquals(1, server.requestCount)
    }
    @Test fun textIsDeliveredBeforeTransportCompletion() = runBlocking {
        server.enqueue(sse(text(1, "early") + done(2)).throttleBody(text(1, "early").toByteArray().size.toLong(), 1, TimeUnit.SECONDS))
        val early = withTimeout(750) { repo.follow("conversation", control).first { it.turn.text == "early" } }
        assertFalse(early.turn.done)
    }
    @Test fun missingDoneKeepsReconnectingUntilDoneWithoutResending() = runBlocking {
        repeat(6) { server.enqueue(sse("")) }
        server.enqueue(sse(done(1)))
        assertTrue(withTimeout(5000) { repo.follow("conversation", control).toList() }.last().turn.done)
        assertEquals(7, server.requestCount)
        repeat(7) { assertEquals("GET", next().method) }
    }
    @Test fun reconnectRetriesServerOutageAndKeepsValidatedCursor() = runBlocking {
        server.enqueue(sse(text(1, "hello")))
        server.enqueue(json("{\"error\":\"Unavailable\"}", 503))
        server.enqueue(sse(done(2)))
        assertEquals("hello", repo.follow("conversation", control, SendRequest("conversation", "hi", ModelChoice(), control)).toList().last().turn.text)
        assertEquals("POST", next().method)
        repeat(2) { val req = next(); assertEquals("GET", req.method); assertEquals("$control:1", req.getHeader("Last-Event-ID")) }
    }
    @Test fun projectCreationUsesWebSentinelAndProjectIdOnlyOnCreate() = runBlocking {
        server.enqueue(json("""{"projects":[{"id":"p","name":"项目","rootLabel":"repo","defaultBranch":"main"}]}"""))
        assertEquals("项目", repo.projects().single().name); assertEquals("/api/chat/projects", next().path)
        server.enqueue(json("""{"project":{"id":"p2","name":"Other"}}""", 201))
        assertEquals("p2", repo.registerProject(" /repos/example ", " Other ").id)
        assertEquals("""{"root":"/repos/example","name":"Other"}""", next().body.readUtf8())
        server.enqueue(json("""{"id":"c","title":"New Chat","project":{"id":"p","name":"项目"}}""", 201))
        assertEquals("p", repo.createConversation(ModelChoice("a", "m"), "p").projectId)
        val body = wireJson.parseToJsonElement(next().body.readUtf8()).jsonObject
        assertEquals("New Chat", body.string("title")); assertEquals("p", body.string("projectId"))
        assertFalse(SendRequest("c", "first", ModelChoice()).json().containsKey("projectId"))
    }
    @Test fun authenticatedMediaDownloadIsBoundedAndDoesNotFollowRedirects() = runBlocking {
        val file = java.io.File.createTempFile("native-media", ".tmp")
        try {
            val origin = server.url("/").toString().trimEnd('/')
            val target = mediaTarget(origin, "/api/files/c/image")!!
            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("image"))
            assertEquals("image/png", repo.downloadChatMedia(target, file, 10))
            assertEquals("image", file.readText()); assertEquals("Bearer test-token", next().getHeader("Authorization"))
            server.enqueue(MockResponse().setBody("too-large"))
            try { repo.downloadChatMedia(target, file, 3); fail("Expected limit") } catch (_: java.io.IOException) { }
            assertFalse(file.exists()); next()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.test/file"))
            try { repo.downloadChatMedia(target, file, 10); fail("Expected redirect refusal") } catch (_: ApiException) { }
            assertFalse(file.exists()); assertEquals(3, server.requestCount)
        } finally { file.delete() }
    }
    @Test fun mediaAuthIsStrictlyOriginAndFilePathBound() {
        val origin = "https://agent.example.test"
        assertTrue(mediaTarget(origin, "/api/files/c/file")!!.authenticated)
        assertTrue(mediaTarget(origin, "$origin/api/files/c/file")!!.authenticated)
        assertFalse(mediaTarget(origin, "https://external.test/api/files/file")!!.authenticated)
        assertFalse(mediaTarget(origin, "https://agent.example.test:8443/api/files/file")!!.authenticated)
        assertFalse(mediaTarget(origin, "$origin/api/files/../../secret")!!.authenticated)
        for (url in listOf("http://external.test/image", "file:///tmp/x", "javascript:alert(1)", "https://user:pass@agent.example.test/api/files/x", "//elsewhere.test/x", "/api/secret"))
            assertNull(url, mediaTarget(origin, url))
    }
    @Test fun publicMediaRequestNeverGetsTokenOrProtocolHeaders() = runBlocking {
        val file = java.io.File.createTempFile("native-public", ".tmp")
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("image"))
            // Exercise the unauthenticated transport with a synthetic local response.
            repo.downloadChatMedia(MediaTarget(server.url("/public.png"), false), file, 10)
            val request = next()
            assertNull(request.getHeader("Authorization")); assertNull(request.getHeader("AgentWeb-Client"))
        } finally { file.delete() }
    }
    @Test fun missingJournalAfterPostEofDoesNotProvePostRejection() = runBlocking {
        server.enqueue(sse(""))
        server.enqueue(json("{\"error\":\"No journal\"}", 404))
        try {
            repo.follow("conversation", control, SendRequest("conversation", "work", ModelChoice(), control)).toList()
            fail("Expected missing journal")
        } catch (e: ApiException) { assertFalse(e.directSendRejected) }
        assertEquals("POST", next().method)
        assertEquals("GET", next().method)
    }
    @Test fun immediatePostRejectionIsDistinguishedFromRecoveryFailure() = runBlocking {
        server.enqueue(json("{\"error\":\"Incompatible protocol\",\"code\":\"protocol_major_mismatch\",\"retryable\":false}", 409))
        try {
            repo.follow("conversation", control, SendRequest("conversation", "work", ModelChoice(), control)).toList()
            fail("Expected rejection")
        } catch (e: ApiException) { assertTrue(e.directSendRejected) }
        assertEquals(1, server.requestCount)
    }
    @Test fun changedRunFailsClosedWithoutMixingText() = runBlocking {
        server.enqueue(sse(text(1, "first")))
        server.enqueue(sse("", "other-run"))
        try { repo.follow("conversation", control).toList(); fail("Expected owner mismatch") }
        catch (_: StreamProtocolException) { }
        assertEquals(2, server.requestCount)
    }
    @Test fun stopUsesExpectedControlIdExactly() = runBlocking {
        server.enqueue(json("{\"ok\":true,\"committed\":true,\"status\":\"running\"}"))
        repo.stop("conversation", control)
        val req = next()
        assertEquals("/api/chat/stop", req.path)
        assertEquals(setOf("conversationId", "expectedControlId"), wireJson.parseToJsonElement(req.body.readUtf8()).jsonObject.keys)
    }
    @Test fun queueIdentityAndNullableEffortAreStableAcrossExplicitChecks() = runBlocking {
        repeat(2) { server.enqueue(json("{\"pending\":true}", 202)) }
        val queued = QueueRequest("conversation", "follow up", ModelChoice("agent", "model", null, "plan"))
        repo.queue(queued); repo.queue(queued)
        val first = next().body.readUtf8()
        assertEquals(first, next().body.readUtf8())
        val body = wireJson.parseToJsonElement(first).jsonObject
        assertTrue(body.string("queueId")!!.matches(Regex("[0-9a-f]{32}")))
        assertEquals(JsonNull, body["effort"])
        assertEquals("plan", body.string("permMode"))
    }
    @Test fun resumeUsesExactHeadWithoutAutomaticRetry() = runBlocking {
        server.enqueue(json("{\"error\":\"Changed head\",\"code\":\"queue_head_changed\",\"retryable\":false}", 409))
        try { repo.resume("conversation", control); fail("Expected conflict") } catch (_: ApiException) { }
        val req = next()
        val body = wireJson.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(control, body.string("expectedHeadItemId"))
        assertEquals(1, server.requestCount)
    }
    @Test fun historyPagingUsesFortyAndExclusiveCursor() = runBlocking {
        server.enqueue(json("""{"conversation":{"id":"conversation","title":"Chat","agent":"agent","model":"model","pinned":1,"active":false,"project":{"name":"Project"}},"messages":[],"queued":[],"queuePaused":true,"messagePage":{"olderCount":41,"nextCursor":"123","limit":40,"compactionCount":0}}"""))
        val detail = repo.detail("conversation", "456")
        assertEquals("/api/chat/conversations/conversation?compact=1&outline=1&messageLimit=40&messageCursor=456", next().path)
        assertTrue(detail.conversation.pinned)
        assertTrue(detail.queuePaused)
        assertEquals("Project", detail.conversation.project)
        assertEquals("123", detail.nextCursor)
    }
    @Test fun anOutlineHistoryPageKeepsWhatTheSummaryNeedsAndThePageSize() = runBlocking {
        server.enqueue(json("""{"outline":true,"conversation":{"id":"conversation","title":"Chat"},"messages":[{"id":"2","role":"assistant","outline":true,"blocks":[{"type":"thinking","content":"","chars":120,"duration":3.5},{"type":"tool","id":"t","name":"Bash","input":{"command":"ls"},"result":"","resultChars":4096}]}],"queued":[],"queuePaused":false,"messagePage":{"olderCount":0}}"""))
        val detail = repo.detail("conversation")
        assertEquals("/api/chat/conversations/conversation?compact=1&outline=1&messageLimit=40", next().path)
        assertTrue(detail.outline)
        assertTrue(detail.messages.single().outline)
        val thought = detail.messages.single().blocks.filterIsInstance<ChatBlock.Thought>().single()
        assertEquals(120, thought.chars)
        assertEquals("", thought.content)
        assertEquals(3500L, thought.durationMs)  // what "Thought for 3 s" reads
        val tool = detail.messages.single().blocks.filterIsInstance<ChatBlock.Tool>().single()
        assertEquals(4096, tool.resultChars)
        assertEquals("", tool.result)
        assertTrue((detail.pageBytes ?: 0) > 0)
    }
    @Test fun oneMessagesFullBlocksAreReadByItsEncodedIds() = runBlocking {
        server.enqueue(json("""{"messageId":"7","blocks":[{"type":"thinking","content":"why","duration":2.5},{"type":"tool","id":"t","name":"Bash","input":{"command":"ls"},"result":"a.txt"}]}"""))
        val blocks = repo.messageBlocks("c/1", "7")
        assertEquals("/api/chat/conversations/c%2F1/messages/7/blocks", next().path)
        assertEquals("why", blocks.filterIsInstance<ChatBlock.Thought>().single().content)
        assertEquals(2500L, blocks.filterIsInstance<ChatBlock.Thought>().single().durationMs)
        assertEquals("a.txt", blocks.filterIsInstance<ChatBlock.Tool>().single().result)
    }
    @Test fun aChatsFirstPageIsSavedAndCachedDetailGivesTheSameDetail() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("1", "2"))))
        val fresh = repo.detail("conversation")
        assertEquals(2, fresh.messages.size)
        assertEquals(fresh, repo.cachedDetail("conversation"))
        val folder = java.io.File(cacheDir, requireNotNull(repo.credentialKey()))
        assertTrue(java.io.File(folder, "chats/conversation.json").isFile)
    }
    @Test fun anUnchangedFirstPageIsAskedForByItsEtagAndReadFromDisk() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("1", "2"))).addHeader("ETag", "W/\"v1\""))
        val fresh = repo.detail("conversation")
        assertNull(next().getHeader("If-None-Match"))
        assertFalse(fresh.notModified)
        server.enqueue(MockResponse().setResponseCode(304).addHeader("ETag", "W/\"v1\""))
        val again = repo.detail("conversation")
        assertEquals("W/\"v1\"", next().getHeader("If-None-Match"))
        assertTrue(again.notModified)
        assertEquals(0, again.pageBytes)
        assertEquals(fresh, again)
        // The saved page keeps its tag, and the tag never leaks into the detail read from it.
        assertEquals(fresh, repo.cachedDetail("conversation"))
        server.enqueue(MockResponse().setResponseCode(304))
        repo.detail("conversation")
        assertEquals("W/\"v1\"", next().getHeader("If-None-Match"))
    }
    @Test fun aWarmUpAndAnOpenOfTheSameChatShareOneRead() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("1"))).setBodyDelay(300, TimeUnit.MILLISECONDS))
        val warm = async(Dispatchers.IO) { repo.detail("conversation") }
        delay(50)
        val open = async(Dispatchers.IO) { repo.detail("conversation") }
        assertEquals(warm.await(), open.await())
        assertEquals(1, server.requestCount)
        // Once it has landed the next open reads again (with the saved page's tag).
        server.enqueue(MockResponse().setResponseCode(304))
        repo.detail("conversation")
        assertEquals(2, server.requestCount)
    }
    @Test fun aWarmUpGivenUpStillLandsForTheOpenThatFollows() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("1"))).setBodyDelay(300, TimeUnit.MILLISECONDS))
        val warm = launch(Dispatchers.IO) { repo.detail("conversation") }
        delay(50); warm.cancelAndJoin()
        assertEquals(listOf("1"), repo.detail("conversation").messages.map { it.text })
        assertEquals(1, server.requestCount)
    }
    @Test fun anUnchangedListIsAskedForByItsEtagAndReadFromMemory() = runBlocking {
        val list = "{\"conversations\":[{\"id\":\"c1\",\"title\":\"One\"}],\"archived\":0}"
        server.enqueue(json(list).addHeader("ETag", "W/\"l1\""))
        val fresh = repo.conversations()
        assertNull(next().getHeader("If-None-Match"))
        server.enqueue(MockResponse().setResponseCode(304).addHeader("ETag", "W/\"l1\""))
        assertEquals(fresh, repo.conversations())
        assertEquals("W/\"l1\"", next().getHeader("If-None-Match"))
        server.enqueue(json("{\"conversations\":[{\"id\":\"c2\",\"title\":\"Two\"}]}").addHeader("ETag", "W/\"l2\""))
        assertEquals(listOf("c2"), repo.conversations().map { it.id })
        assertEquals("W/\"l1\"", next().getHeader("If-None-Match"))
        // A server without list ETags is never sent If-None-Match.
        server.enqueue(json(list))
        repo.conversations(); next()
        server.enqueue(json(list))
        repo.conversations()
        assertNull(next().getHeader("If-None-Match"))
    }
    @Test fun aChangedFirstPageReplacesTheSavedPageAndItsEtag() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("1"))).addHeader("ETag", "W/\"v1\""))
        repo.detail("conversation"); next()
        server.enqueue(json(page("conversation", listOf("1", "2"))).addHeader("ETag", "W/\"v2\""))
        val changed = repo.detail("conversation")
        assertEquals("W/\"v1\"", next().getHeader("If-None-Match"))
        assertFalse(changed.notModified)
        assertEquals(listOf("1", "2"), repo.cachedDetail("conversation")!!.messages.map { it.text })
        server.enqueue(json(page("conversation", listOf("1", "2"))))
        repo.detail("conversation")
        assertEquals("W/\"v2\"", next().getHeader("If-None-Match"))
    }
    @Test fun aServerWithoutEtagsIsNeverSentIfNoneMatch() = runBlocking {
        val repo = cachedRepo()
        repeat(2) {
            server.enqueue(json(page("conversation", listOf("1"))))
            repo.detail("conversation")
            assertNull(next().getHeader("If-None-Match"))
        }
    }
    @Test fun anOlderPageNeverSendsTheNewestPagesEtag() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("3", "4"))).addHeader("ETag", "W/\"v1\""))
        repo.detail("conversation"); next()
        server.enqueue(json(page("conversation", listOf("1", "2"))))
        repo.detail("conversation", "3")
        assertNull(next().getHeader("If-None-Match"))
    }
    @Test fun anotherAccountNeverSeesThePageAndItsFolderIsRemovedOnSave() = runBlocking {
        val first = cachedRepo("token-one")
        server.enqueue(json(page("conversation", listOf("1"))))
        first.detail("conversation")
        assertNotNull(first.cachedDetail("conversation"))
        val second = cachedRepo("token-two")
        assertNull(second.cachedDetail("conversation"))
        // The per-account folder rule still holds: another account's save removes the first's folder.
        second.saveConversations(emptyList())
        assertFalse(java.io.File(cacheDir, requireNotNull(first.credentialKey())).exists())
    }
    @Test fun anOlderPageReadLeavesTheNewestPageCached() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("3", "4"))))
        repo.detail("conversation")
        server.enqueue(json(page("conversation", listOf("1", "2"))))
        repo.detail("conversation", "3")
        assertEquals(listOf("3", "4"), repo.cachedDetail("conversation")!!.messages.map { it.id })
    }
    @Test fun signingOutRemovesSavedChatPages() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("conversation", listOf("1"))))
        repo.detail("conversation")
        assertNotNull(repo.cachedDetail("conversation"))
        repo.clearConversationCache()
        assertNull(repo.cachedDetail("conversation"))
    }
    @Test fun onlyTheFortyMostRecentlyWrittenChatsAreKept() = runBlocking {
        val repo = cachedRepo()
        repeat(41) { index ->
            server.enqueue(json(page("chat$index", listOf("$index"))))
            repo.detail("chat$index")
            // Trimming goes by the file's write time; keep the writes apart even on a coarse clock.
            Thread.sleep(3)
        }
        assertNull(repo.cachedDetail("chat0"))
        assertNotNull(repo.cachedDetail("chat1"))
        assertNotNull(repo.cachedDetail("chat40"))
        val pages = java.io.File(java.io.File(cacheDir, requireNotNull(repo.credentialKey())), "chats")
            .listFiles()!!.filter { it.name.endsWith(".json") }
        assertEquals(40, pages.size)
    }
    @Test fun aPageOverThreeMegabytesIsNotKept() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("huge", listOf("x".repeat(3 * 1024 * 1024)))))
        repo.detail("huge")
        assertNull(repo.cachedDetail("huge"))
    }
    @Test fun deletingAChatRemovesItsSavedPage() = runBlocking {
        val repo = cachedRepo()
        server.enqueue(json(page("gone", listOf("1"))))
        repo.detail("gone")
        assertNotNull(repo.cachedDetail("gone"))
        server.enqueue(json("""{"ok":true}"""))
        repo.deleteConversation("gone")
        assertNull(repo.cachedDetail("gone"))
    }
    @Test fun redirectsDoNotForwardCredentialsOrReplayMutations() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/other")))
        try { repo.createConversation(ModelChoice()); fail("Redirect must be refused") } catch (e: ApiException) { assertEquals(307, e.status) }
        assertEquals(1, server.requestCount)
    }
    @Test fun optionalTokenProviderCanOmitAuthorization() = runBlocking {
        server.enqueue(json("{\"conversations\":[]}"))
        HttpAgentRepository(server.url("/").toString().trimEnd('/'), TokenProvider { null }).conversations()
        assertNull(next().getHeader("Authorization"))
    }
    @Test fun debugUrlPolicyIsStrictlyLoopback() {
        assertEquals("http://127.0.0.1:18892", normalizeBaseUrl("http://127.0.0.1:18892/", true))
        assertEquals("http://localhost:18892", normalizeBaseUrl("http://localhost:18892", true))
        listOf("http://10.0.2.2:18892", "http://example.com", "http://localhost.evil.test", "https://user:pass@example.com",
            "https://example.com/chat", "https://example.com?token=value").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { normalizeBaseUrl(value, true) }
        }
        assertThrows(IllegalArgumentException::class.java) { normalizeBaseUrl("http://localhost:18892", false) }
    }
}
