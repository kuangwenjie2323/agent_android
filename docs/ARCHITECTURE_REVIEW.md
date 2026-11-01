# Architecture review, 2026-10-20

Reviewed by Claude (lead) from the code at 742dc72, the phone logs uploaded 2026-10-20 (builds 420452, 421141,
421268) and measurements on the phone. Work is executed by DeepSeek flash (max effort) from the briefs in
`worker-briefs/` (`tools/deepseek-worker.py`), one task at a time; Claude reviews and commits each.

## What the evidence says

| Finding | Evidence | Effect on the user |
|---|---|---|
| Chat contents live only in memory | `AgentViewModel.chatCache` is a map; only the chat list is saved (`saveConversations`) | After any process end (crash, swipe from recents, update, Android reclaiming it) every chat is fetched again, ~1-1.5 s each from China |
| A stale cached tail is replaced visibly | Phone, 421268: the heavy chat shows its old tail, then the fresh page ~3 s later | The screen jumps after opening |
| The background follower replays whole turns | `AgentWorkService.followTurn` follows with no previous state; log: streams from sequence 12607 while another was at 26257 | Thousands of events over a slow link on every app switch; a reopened running chat rebuilds its turn from the first event ("renders from the start") |
| Quick app switches churn streams | 6 foreground/background switches in one minute; foreground and "following in the background" in the same second (15:41:44); two streams for one chat | Double traffic, reconnect storms, battery |
| Turn replays are as long as the turn | A 33,000-event turn; the client requires seq == last + 1, so the server cannot compress history today | Any late joiner (new process, second device, web) downloads and re-renders every token |
| Main-thread I/O reaches users first | 420452 crashed on every return (`evictAll` on the main thread, NetworkOnMainThreadException); unit tests and release checks did not see it | Crashes with no warning |
| One view model does almost everything | `AgentViewModel.kt` 1,400 lines, ~96 functions, list + chat + streaming + queue + forks + archive + search + memory | Every change touches the same file; races between features (the undo/archive race, the swipe state) are easy to make |
| Heavy tool chains | Chat 7c95273c: 38 messages, 1.77 MB of tool blocks; opening it: 3 frames, 2 janky (p90 89 ms) | Slow first frame on long agent chats (to be measured properly) |

Not app problems, for the record: 2026-10-20 21:01-22:05 the server was unreachable because the computer was
restarted from the desktop at 20:59 and only came back at 22:05; the turn running then ended with "the server
restarted mid-reply".

## Plan (in order)

1. **T1 Chat pages on disk, no jump on refresh** (`worker-briefs/t1-chat-disk-cache.md`): the newest page of up to
   40 chats in app-private storage per server+credential, removed on sign-out; open from memory, then disk, then
   network; an identical fresh page changes nothing; an `opened` diagnostics line per open (source, first content ms,
   first visible index).
2. **T2 One stream per running turn** (`t2-one-stream-per-turn.md`): the hand-over carries the position, a 5 s
   grace before handing over, never two followers, resume from the furthest position, `follow started` diagnostics.
3. **T3 Main-thread safety** (`t3-main-thread-safety.md`): repository methods safe by construction, StrictMode
   violations logged (not fatal) in the installed builds, release checks fail on them and cover the 420452 path.
4. **T4 Compressed history replay** (server + app protocol): with a client capability header, the server merges
   consecutive text/thinking events of history into one event carrying the range it covers (`seq` .. `through`);
   the reducer accepts it; old clients unchanged. A reopened running turn then catches up in one screenful.
5. **T5 Split AgentViewModel** (design first, then in steps behind the existing tests): conversation list, open chat
   session (load, follow, send, steer, queue, forks), archive and search, memory; one owner per concern.
6. **T6 Heavy chat rendering**: measure first (frames and first-content time on chat 7c95273c with T1's
   diagnostics), then move block parsing and step summaries off the main thread and memoize them if it is the cost.

Release checks gain a case for each fixed bug (the 420452 return path, a reopened running turn, a chat opened after
the process was killed).

## Status, 2026-10-21 02:00

| Task | Commits | Measured |
|---|---|---|
| Crash of 420452 | 742dc72 (from the AgentWeb DeepSeek chat), a7f588c | The return path (Home 20 s, back) no longer crashes |
| T1 chat pages on disk | fe1893a | Cold open of a long chat: content after 65-70 ms from disk instead of 6.2 s; the fresh page no longer moves the screen |
| T2 one stream per turn | 16a8aaa | Hand-over after 5 s: the follower resumed at event 57, not 0; one stream at a time; the answer was complete on return |
| T3 main-thread safety | a7f588c, 6600891 | StrictMode logs only 8 known start-up disk reads (sign-in key, settings) |
| T4 merged history replay | bb9f425 (server, live), 756d658 | Synthetic 30,000-delta turn: 34x fewer events, 14x fewer bytes; a resumed answer is no longer typed out again |
| T5 outline pages | c4521e1 (server, live), a7118a8 | Real chats 2.0-2.9x fewer bytes; cold open fresh page 0.65 s (outline, night-time network) |
| Send never resent after a broken handshake | 6600891 | A message whose TLS handshake broke is sent again instead of waiting 32 s and going back to the box |

Still open: T5 split of AgentViewModel (design first); heavy chats as turn summaries (the heaviest outline page is
still 123 KB gzip: 482 steps); settings and the sign-in key loading asynchronously; a direct LAN connection at
home (the user's decision: it opens a listener on the home network).

## Design: splitting AgentViewModel (T6)

`AgentViewModel.kt` is 1,597 lines with 64 public functions and 43 private fields after the night's work. Every
feature lands in it, so unrelated changes collide (the undo/archive race, the stale-pager and hand-over fixes all
touched the same follow code). The split keeps one public face so no screen changes.

**Shape.** `AgentViewModel` stays the class the UI holds and keeps `state: StateFlow<ClientState>`; it becomes a
facade that forwards each call to one owner. Owners are plain classes (not ViewModels) built by it with what they
need: the repository, the `viewModelScope`, the generation/epoch guards, and a small `StateHost` that reads
`ClientState` and applies an update to the slice the owner is responsible for.

| Owner | Takes over |
|---|---|
| `MemoryController` | memory, memoryFile, consolidateMemory |
| `ClaudeSessionsController` | showClaudeSessions, refreshClaudeSessions, openClaudeSession, refreshClaudePreview, olderClaudeHistory, continueClaudeSession, its history cache |
| `ArchiveController` | openArchive, closeArchive, setPinned, setArchived, setArchiveDays, deleteConversation, the pending-change ledger and recentlyArchived |
| `ConversationListController` | refresh, refreshList, search (with the content search), showEmpty, loadPreviews, listShown and prefetch, adoptSeen, projects |
| `ChatComposer` | draft, attachments (read/add/remove/owner/loading/failure), the saved drafts per chat |
| `ChatStream` | open, openById, back, reload, loadAndFollow, follow, yieldStream, onBackground/onForeground, the memory and disk caches, open diagnostics, loadOlder, loadMessageBlocks |
| `ChatControls` | send, steer, queue, resumeQueue, stop, retry, edit, forks/openParent, answer, side questions, suggestions, taskOutput/stopTask, readFile |

**Steps** (each one DeepSeek task, behaviour unchanged, the existing 440+ tests green and moved next to their owner
where they test only it; no screen file changes; one task at a time, reviewed and phone-checked before the next):
1. MemoryController and ClaudeSessionsController (least coupled).
2. ArchiveController.
3. ConversationListController.
4. ChatComposer.
5. ChatStream and ChatControls together (they share the open chat's lifecycle; the riskiest step, last).

Not to do in the split: changing behaviour, renaming state fields the UI reads, or touching the repository.

## Review, 2026-11-01 (after the move to the Mac)

Reviewed by Claude from agent_android 708183d and workagent f0cb581, the nginx and AgentWeb logs of 2026-11-01
(377 phone requests), the phone's upload of 2026-10-31 and release run 437757. The whole stack now runs on one
MacBook Pro: Cloudflare tunnel → nginx edge (passkey check through kare-access) → AgentWeb (stdlib
ThreadingHTTPServer, SQLite in WAL mode, an event journal per run, agents as Claude Code CLI processes on DeepSeek),
started by launchd.

### What holds up

| Area | Evidence |
|---|---|
| History protocol | Journal with resumable sequence numbers, merged replay (T4), outline pages (T5), chat pages on disk (T1) and now page ETags: a cold open shows content at 0 ms from memory or ~65 ms from disk; 69 of today's 101 chat-page requests were 304s with no body |
| Network health | Run 437757 on Wi-Fi + VPN: 0 failed requests, 0 stream reconnects, average 646-711 ms, p95 969-1665 ms (420317 baseline 0.9 s / 2.6 s) |
| Stability | No crash since 422033; StrictMode reports only the 33 known start-up disk accesses; PSS 172-180 MB |
| Security | Only the tunnel reaches the edge; passkeys at the edge; every private directory opened without following symlinks; Git sandboxed on both systems (bwrap, Seatbelt) |
| Tests | 444 app unit tests, 1276 server tests passing on the Mac, a phone release check run by DeepSeek and reviewed by Claude |

### Risks and costs, most important first

| # | Finding | Evidence | Effect |
|---|---|---|---|
| R1 | One machine holds everything, with no copy elsewhere | `chat.db` 33 MB; 35 hand-made copies (731 MB) next to it on the same disk, the newest from 10-19; R2 credentials exist but nothing is backed up there; the Linux disk is the only other copy and is being retired | A disk failure or a lost laptop loses every chat, memory and project state |
| R2 | The laptop is the server | `sleep 0` is set, but a closed lid without an external display still sleeps the Mac; a restart takes the service down until login (the 10-20 outage on Linux was the same kind) | Outages the phone can only report as "computer unreachable" |
| R3 | An open chat polls the whole list every 6 s | `awaitServerActivity` reads `/api/chat/conversations` to watch one row: 102 full responses today, all 200 | A round trip every 6 s over the tunnel for a 2.5 KB answer that is almost always the same |
| R4 | The list needs one request per row for its previews | `loadPreviews`: 39 `?messageLimit=1` requests today, three at a time | The list fills in over several round trips |
| R5 | Agents, archive and projects are reloaded together every ~24 s | 28 requests each today, all 200 | Steady background traffic for data that changes rarely |
| R6 | Comfy advice and catalog are recomputed constantly | 10-31 upload: 40 recommendation calls in 5 min (each a model call, 13 cancelled): every pause in typing and every return to the screen asks again, with no cache. `/api/comfy/workflows` starts the plugin process on every call: 1.2-3.5 s each, 9 calls today | Model cost and a slow 创作 tab |
| R7 | A chat opened for the first time is fetched twice; a cold start can show an older copy first | Two identical 142 KB requests in one second for 7c95273c; F15: `changed` true with source `memory`, replaced after 545 ms although the warm-up had already fetched the new page | Wasted bytes; a visible swap |
| R8 | Logs grow without limit | `nginx-access.log` 14.5 MB, `agentweb.log` 6.7 MB, no rotation | Disk use and slow log reading over months |
| R9 | Leftovers from Linux | The tunnel still routes harness, pi and proxy to services that do not run here (harness answers 502); the Codex daemon is off (no Codex CLI on the Mac); README says 0.5.0, the app is 0.8.0 | Dead public hostnames; a provider missing from the agent list |
| R10 | Large files keep collecting features | `AgentViewModel.kt` 1,526 lines and 104 functions (split step 1 of 5 done); server `git_status.py` 2,023, `comfy_studio.py` 1,660, `agent_server.py` 1,415 | Changes collide; reviews get harder |
| R11 | The server's tests run only by hand, and its macOS port was only tested on macOS | agent_android has CI (Android CI and UI review on each push to the PR); kare-claw has none. The UI review failed on 10-31 with a flaky ComfyViewModelTest | A Linux regression or a missed test run goes unnoticed; a flaky red check is ignored |

Not a problem, for the record: `POST /api/chat/message` shows p50 8 s and p95 35 s in the server log because the
response is the turn's own event stream; the first event comes after ~1 s and the first text after 1.6-3.7 s (the
model).

### Plan

| Step | Change | Size | Expected |
|---|---|---|---|
| O1 | List ETag: `_list_conv` sets the conditional flag; the repository sends If-None-Match for the list | Small, same mechanism as the page ETag | The 6 s watch and list refreshes become 304s |
| O2 | Comfy: the server keeps the workflow list until the catalog files change; the app caches advice per (prompt, channel), waits longer before asking and does not ask again on return | Small | Workflows in milliseconds; a fraction of the model calls |
| O3 | Nightly SQLite backup to a private R2 bucket (online `.backup`, keep 14) and a decision on the 35 local copies | Small; deleting the local copies is the user's call | A copy that survives the laptop |
| O4 | Log rotation for nginx and AgentWeb (newsyslog or the launcher) | Small | Bounded logs |
| O5 | Previews in the list response; the warm-up shares its fetch with an open in flight and updates memory | Medium, server and app | No N+1 requests; no double fetch; no swap |
| O6 | Agents/archive/projects: ETags or a slower refresh | Small | Less background traffic |
| O7 | CI on GitHub: app unit tests and lint; server `run_tests.py` on macOS and Ubuntu | Small | Every push tested on both systems |
| O8 | Continue the AgentViewModel split (steps 2-5) | Large, already designed above | Smaller owners |
| O10 | Attention first: the list starts with the chats that wait on the user (a question, a result to review, a failure), and a notification goes out only then | Medium, server and app | What needs a person is seen first; no other interruptions |
| O11 | Background work has a limit: a long shell command moves to the background so a mid-turn message lands at the next step, and background jobs left after a turn stop after 30 minutes with a note of what was stopped | Medium, server (runner) | No job runs on unseen; steering lands sooner |
| O12 | Chat state as one stage table (needs you / queued / working / idle / failed), first matching row wins, used by the server payload and the app alike | Small to medium | One meaning for every status label |
| O13 | Check the queue and journal against the outbox pattern: a message's receipt and its pending effect written in one transaction | Small, review first | No lost or doubled send after a crash |
| O14 | A repository agent on Claude Code (not DSH) for agent_android and kare-claw: answers when asked in an issue or pull request, runs the tests, proposes a change, and otherwise stays quiet | Medium | Routine fixes and checks without opening a session |
| O9 | Decisions for the user: the tunnel's dead routes (DSH is not used, so harness can go), Codex on the Mac, an always-on setup (lid, power, auto-login) | - | - |

O10-O13 take ideas from deepseek-ai/dsh-superagent-prototype (MIT, a research prototype for a GitHub and Feishu
team agent on DeepSeek Harness): take as little of a person's attention as possible, a panel of only what needs a
person, a 5 s foreground limit with a 30 min cap on background jobs, ticket stages as a first-match table, and an
outbox. Its code is not used; O14 is built on Claude Code instead of DeepSeek Harness.

### Done on 2026-11-01

| Step | Commits | Measured |
|---|---|---|
| O1 list ETag | agent_android and workagent, 2026-11-01 | Build 438353 on the phone: after the first 200, every 6 s list read was `304 0` |
| O2 Comfy caches | same day | The plugin lists workflows once until its files change (829 ms cold, then 3-4 ms); advice is asked once per prompt and channel, 1.5 s after typing stops |
| O3 backup | workagent ops/agentweb-db-backup.py; launchd com.karewinkcloud.workagent-nightly at 04:30 | 8.5 MB gzip in the private bucket agentweb-backups (anonymous GET refused); restored copy passes integrity_check with the live counts (92 chats, 837 messages); the 35 local copies (731 MB) removed |
| O4 log rotation | the launcher's `nightly` step | Logs over 10 MB rotate to five gzip generations; nginx keeps writing after the copy-truncate |
| O5 list summaries, one read per chat | agent_android and workagent, 2026-11-01 | The list carries each row's message count and newest words (cached per chat change on the server): no `?messageLimit=1` read after a cold start (39 the day before); a row whose last turn ended in tool calls shows the words before them instead of nothing; a warm-up and an open share one first-page read (no page read twice in a second); a warm-up's fresh page replaces the saved copy in memory |
| O6 ETags for agents, projects, archive | same | After the first 200 each re-read was `304 0` on build 438403 |
| O7 CI | kare-claw .github/workflows/agentweb-tests.yml; agent_android ClaudeSessionsViewModelTest | The server suite runs on Ubuntu (git 2.56, bubblewrap) on every push; green on the third run (1283 tests). The first runs found two faults the Mac could not show: the Mac port listed O_PATH directories with os.listdir(fd), which fails on Linux (every project workspace), and tests reached ~/.agentweb, which they had created on the Mac. The app's flaky UncaughtExceptionsBeforeTest was ClaudeSessionsViewModelTest resuming on Dispatchers.Main after resetMain (a read still blocked in OkHttp); its teardown now waits for the cancelled scope |
