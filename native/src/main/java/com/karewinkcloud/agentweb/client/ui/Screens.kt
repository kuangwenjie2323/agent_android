@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.karewinkcloud.agentweb.client.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.karewinkcloud.agentweb.client.R
import com.karewinkcloud.agentweb.client.R.string as S
import com.karewinkcloud.agentweb.client.core.*
import com.karewinkcloud.agentweb.client.data.*
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun AgentWebApp(vm: AgentViewModel, settings: SettingsViewModel, studio: ComfyViewModel, openBrowser: (String) -> Unit,
    passkey: PasskeyProvider) {
    val initialScreen = remember(vm) { screenSnapshot(vm.state.value) }
    val state = vm.screenState.collectAsStateWithLifecycle(initialValue = initialScreen).value
    val positions = remember(vm, vm.appliedConnection, state.signInRequired) { linkedMapOf<String, ReadingPosition>() }
    var modelsOpen by rememberSaveable { mutableStateOf(false) }
    val showSettings by settings.showSettings.collectAsStateWithLifecycle()
    LaunchedEffect(showSettings) { if (showSettings) { vm.selectTab(AppTab.SETTINGS); settings.settingsSeen() } }
    LaunchedEffect(vm) {
        vm.frameClock = kotlin.coroutines.coroutineContext[MonotonicFrameClock]
        try { kotlinx.coroutines.awaitCancellation() } finally { vm.frameClock = null }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.onForeground() }
    BackHandler(!modelsOpen && (state.chat != null || state.claudePreview != null || state.tab != AppTab.CONVERSATIONS)) {
        if (state.chat != null || state.claudePreview != null) vm.back() else vm.selectTab(AppTab.CONVERSATIONS)
    }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
            val panes = panePolicy(maxWidth.value.toInt(), maxHeight.value.toInt(), LocalDensity.current.fontScale)
            val detail = state.chat != null || state.claudePreview != null
            val busy = state.creating || state.claudePreview?.adopting == true || state.chat?.let {
                it.controlBusy || it.attachmentLoading
            } == true
            Row(Modifier.fillMaxSize().imePadding()) {
                if (panes.rail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.background,
                        windowInsets = WindowInsets(0, 0, 0, 0)) {
                        Column(Modifier.width(88.dp).verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            AppTab.entries.forEach { tab ->
                                val (icon, label) = destination(tab)
                                NavigationRailItem(selected = state.tab == tab, enabled = !busy,
                                    onClick = { if (state.tab != tab) vm.selectTab(tab) else if (detail) vm.back() },
                                    icon = { AppIcon(icon) }, label = { Text(label) })
                            }
                        }
                    }
                    VerticalDivider()
                }
                Column(Modifier.weight(1f)) {
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val availableHeight = maxHeight
                        val split = panes.split && !state.signInRequired &&
                            state.tab in listOf(AppTab.CONVERSATIONS, AppTab.CLAUDE)
                        val showList = !state.signInRequired && (split || !detail)
                        Row(Modifier.fillMaxSize()) {
                            if (showList && state.tab in listOf(AppTab.CONVERSATIONS, AppTab.CLAUDE)) {
                                Column(if (split) Modifier.width(288.dp) else Modifier.weight(1f)) {
                                    if (state.tab == AppTab.CLAUDE) {
                                        ClaudeSessionsScreen(state.claude, vm, state.claudePreview?.session?.id,
                                            state.chat?.conversation?.id, !busy)
                                    } else ConversationList(state, vm, !busy)
                                }
                                if (split) VerticalDivider()
                            }
                            if (!showList || split || state.tab == AppTab.CREATE || state.tab == AppTab.SETTINGS) {
                                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                                    val limit = when (state.tab) {
                                        AppTab.SETTINGS -> 680.dp
                                        AppTab.CREATE -> Dp.Unspecified
                                        else -> 840.dp
                                    }
                                    Column(Modifier.widthIn(max = limit).fillMaxSize()) {
                                        when {
                                            state.tab == AppTab.SETTINGS -> SettingsScreen(settings, openBrowser, passkey,
                                                state.agents.find { it.id == state.choice.agent }?.label(state.choice.model).orEmpty(), { modelsOpen = true })
                                            state.signInRequired -> {
                                                ScreenTitle(destination(state.tab).second)
                                                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
                                                    Text(tr(S.sign_in_title), style = MaterialTheme.typography.headlineLarge)
                                                    Text(tr(S.sign_in_hint), Modifier.padding(vertical = 16.dp))
                                                    state.error?.let { ErrorBlock(it) }
                                                    Button({ vm.selectTab(AppTab.SETTINGS) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(tr(S.open_sign_in)) }
                                                }
                                            }
                                            state.chat != null -> ChatScreen(state, vm, availableHeight, positions) { modelsOpen = true }
                                            state.claudePreview != null -> key(state.claudePreview.session.id) {
                                                ClaudeHistoryScreen(state.claudePreview, vm)
                                            }
                                            state.tab == AppTab.CREATE -> ComfyScreen(studio,
                                                (availableHeight - 176.dp).coerceIn(96.dp, 320.dp), panes.split)
                                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                Text(tr(if (state.tab == AppTab.CLAUDE) S.select_session else S.select_chat),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                            if (panes.inspector && split && state.chat != null) {
                                VerticalDivider()
                                TaskInspector(state.chat, vm)
                            }
                        }
                    }
                    if (!panes.rail && !detail) AppNavigation(state.tab, vm::selectTab)
                }
            }
        }
    }
    if (modelsOpen) ModelSheet(state.agents, state.choice, vm::choose, vm::refresh) { modelsOpen = false }
}

@Composable
private fun destination(tab: AppTab) = when (tab) {
    AppTab.CONVERSATIONS -> R.drawable.aw_chat to tr(S.conversations)
    AppTab.CREATE -> R.drawable.aw_create to tr(S.studio)
    AppTab.CLAUDE -> R.drawable.aw_terminal to "Claude Code"
    AppTab.SETTINGS -> R.drawable.aw_settings to tr(S.settings)
}

@Composable
private fun TaskInspector(chat: ChatState, vm: AgentViewModel) {
    val live by vm.liveTurn.collectAsStateWithLifecycle()
    val current = live?.takeIf { it.conversationId == chat.conversation.id && it.runId == chat.live?.runId }
    val last = chat.messages.lastOrNull { it.role == "assistant" }
    val blocks = current?.blocks ?: if (chat.running) emptyList() else last?.blocks.orEmpty()
    val tools = blocks.filterIsInstance<ChatBlock.Tool>()
    key(chat.conversation.id) {
        Column(Modifier.width(280.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr(S.task_details), style = MaterialTheme.typography.titleLarge)
            Text(chat.conversation.project ?: tr(S.default_project), color = MaterialTheme.colorScheme.primary)
            Text(chat.liveModel ?: last?.model ?: chat.conversation.choice.model)
            if (chat.running) Text(tr(S.running), style = MaterialTheme.typography.labelLarge)
            if (chat.queued.isNotEmpty()) Text(tr(S.queue_count, chat.queued.size))
            if (current != null && current.done) {
                TurnFooter(ChatMessage(current.runId, "assistant", current.blocks, usage = current.usage), alwaysVisible = true)
            } else if (current == null && !chat.running && last != null) TurnFooter(last, alwaysVisible = true)
            if (tools.isNotEmpty()) {
                HorizontalDivider()
                Text(tr(S.recent_tools), style = MaterialTheme.typography.titleMedium)
                tools.takeLast(12).asReversed().forEach { tool ->
                    TraceStep(toolCommand(tool), tool.status, tool.durationMs)
                    compactToolDiff(tool)?.let { CodeBlock(it, "diff") }
                }
            }
        }
    }
}

@Composable
internal fun AppNavigation(selected: AppTab, onSelect: (AppTab) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.background, windowInsets = WindowInsets(0, 0, 0, 0)) {
        AppTab.entries.forEach { tab ->
            val (icon, label) = destination(tab)
            NavigationBarItem(selected == tab, { onSelect(tab) }, icon = { AppIcon(icon) },
                label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
internal fun Toolbar(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null, onSettings: (() -> Unit)? = null,
    onNew: (() -> Unit)? = null, newEnabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) ActionIcon(R.drawable.aw_back, tr(S.back), onClick = onBack)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onNew != null) ActionIcon(R.drawable.aw_plus, tr(S.new_chat), newEnabled, onNew)
        if (onSettings != null) ActionIcon(R.drawable.aw_settings, tr(S.settings), onClick = onSettings)
    }
}

@Composable
private fun ColumnScope.ConversationList(state: ClientState, vm: AgentViewModel, enabled: Boolean) {
    val list = rememberLazyListState()
    var menu by remember { mutableStateOf(false) }
    val visibleIds by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } } }
    LaunchedEffect(visibleIds, state.conversations) { vm.loadPreviews(visibleIds) }
    ScreenTitle(tr(S.conversations)) {
        Box {
            ActionIcon(R.drawable.aw_more, tr(S.more)) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text(tr(S.overflow_empty)) }, trailingIcon = { if (state.showEmpty) AppIcon(R.drawable.aw_check) },
                    onClick = { vm.showEmpty(!state.showEmpty); menu = false })
                DropdownMenuItem(text = { Text(tr(S.refresh)) }, enabled = !state.refreshing, onClick = { vm.refresh(); menu = false })
            }
        }
    }
    TextField(state.search, vm::search, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
        shape = RoundedCornerShape(24.dp), placeholder = { Text(tr(S.search_conversations), style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = { AppIcon(R.drawable.aw_search) },
        colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        trailingIcon = { if (state.search.isNotEmpty()) ActionIcon(R.drawable.aw_close, tr(S.close)) { vm.search("") } })
    Box(Modifier.weight(1f)) {
        PullToRefreshBox(state.refreshing, vm::refresh) {
            LazyColumn(state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxSize()) {
                if (state.error != null) item("error") { ErrorBlock(state.error, vm::refresh, tr(S.refresh)) }
                if (state.sections.isEmpty() && !state.refreshing) item("empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(tr(if (state.search.isEmpty()) S.empty_list else S.no_matches), style = MaterialTheme.typography.titleLarge)
                        if (state.search.isEmpty()) Text(tr(S.empty_list_hint), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                state.sections.forEach { section ->
                    item("group-${section.group}") { Text(tr(when(section.group) {
                        ConversationGroup.TODAY -> S.today; ConversationGroup.YESTERDAY -> S.yesterday; else -> S.older
                    }), Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(section.conversations, key = { it.id }) { conversation -> ConversationRow(
                        conversation, state.agents, conversation.id == state.chat?.conversation?.id, enabled
                    ) { if (conversation.id != state.chat?.conversation?.id) vm.open(conversation) } }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = { if (enabled) vm.newChat() }, icon = { AppIcon(R.drawable.aw_plus) },
            text = { Text(tr(if (state.creating) S.loading else S.new_chat)) }, containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp))
    }
}

@Composable
internal fun ConversationRow(conversation: Conversation, agents: List<Agent>, selected: Boolean = false, enabled: Boolean = true, onOpen: () -> Unit) {
    val model = agents.find { it.id == conversation.choice.agent }?.label(conversation.choice.model)
        ?: conversation.choice.model.ifBlank { tr(S.assistant) }
    Surface(onClick = onOpen, enabled = enabled, shape = MaterialTheme.shapes.medium,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).semantics { this.selected = selected }) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Text(modelBadge(conversation.choice), style = MaterialTheme.typography.labelMedium) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(conversationTitle(conversation), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${compactModelLabel(model)}: ${plainPreview(conversation.preview).ifBlank { if (conversation.messageCount == null) "…" else tr(S.unused_chat) }}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                conversation.project?.takeIf { it.isNotBlank() }?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            }
            if (conversation.running) Text("● ${tr(S.running)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            else if (conversation.updatedAt > 0) Text(conversationTime(conversation.updatedAt), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun modelBadge(choice: ModelChoice): String = when {
    choice.agent == "deepseek" || choice.model.contains("deepseek", true) -> "DS"
    choice.model.contains("opus", true) -> "Op"
    choice.model.contains("sonnet", true) -> "So"
    choice.model.contains("grok", true) -> "Gk"
    choice.model.contains("gpt", true) -> "G" + choice.model.filter(Char::isDigit).take(1)
    else -> choice.model.ifBlank { choice.agent }.take(2).uppercase().ifBlank { "AI" }
}
internal fun conversationTime(seconds: Long, today: java.time.LocalDate = java.time.LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val date = Instant.ofEpochSecond(seconds).atZone(zone)
    return date.format(DateTimeFormatter.ofPattern(if (date.toLocalDate() == today) "HH:mm" else "M/d"))
}

private data class ReadingPosition(val messageId: String, val offset: Int)

@Composable
private fun ColumnScope.ChatScreen(state: ClientState, vm: AgentViewModel, availableHeight: Dp,
    positions: MutableMap<String, ReadingPosition>, onModels: () -> Unit) {
    val chat = state.chat ?: return
    var overflow by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Toolbar(conversationTitle(chat.conversation), chat.conversation.project ?: tr(S.default_project), vm::back) }
        Box {
            ActionIcon(R.drawable.aw_more, tr(S.more)) { overflow = true }
            DropdownMenu(overflow, { overflow = false }) {
                DropdownMenuItem(text = { Text(tr(S.model_settings)) }, onClick = { overflow = false; onModels() })
                DropdownMenuItem(text = { Text(tr(S.reconnect)) }, onClick = { overflow = false; vm.reload() })
            }
        }
    }
    if (availableHeight >= 340.dp) chat.conversation.lineage?.let { lineage ->
        val parentTitle = lineage.parentTitle?.takeIf { it.isNotBlank() }
            ?: state.conversations.find { it.id == lineage.parentConversationId }?.let { conversationTitle(it) }
            ?: tr(S.variant_parent)
        AssistChip(onClick = vm::openParent, label = { Text(tr(S.variant_of, parentTitle), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { AppIcon(R.drawable.aw_back) }, modifier = Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp))
    }
    key(chat.conversation.id) {
        val list = rememberLazyListState()
        val id = chat.conversation.id
        val anchor = remember { positions[id] }
        var followTail by rememberSaveable { mutableStateOf(anchor == null) }
        var restored by remember { mutableStateOf(anchor == null) }
        LaunchedEffect(chat.loading) {
            if (chat.loading || restored || anchor == null) return@LaunchedEffect
            val index = chat.messages.indexOfFirst { it.id == anchor.messageId }
            if (index >= 0) {
                val header = if (chat.nextCursor != null) 1 else 0
                list.scrollToItem(index + header, anchor.offset)
            } else followTail = true
            restored = true
        }
        val latestMessages by rememberUpdatedState(chat.messages)
        DisposableEffect(id) {
            onDispose {
                if (restored) {
                    val first = list.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                        latestMessages.any { it.id == item.key }
                    }
                    positions.remove(id)
                    if (!followTail && first != null) {
                        val offset = if (first.index == list.firstVisibleItemIndex) list.firstVisibleItemScrollOffset else 0
                        positions[id] = ReadingPosition(first.key as String, offset)
                        if (positions.size > 40) positions.remove(positions.keys.first())
                    }
                }
            }
        }
        var automaticScroll by remember { mutableStateOf(false) }
        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress to list.canScrollForward }.distinctUntilChanged().collect { (scrolling, canForward) ->
                if (scrolling && !automaticScroll) followTail = false
                if (restored && !scrolling && !canForward) followTail = true
            }
        }
        LaunchedEffect(list, followTail, chat.loading) {
            snapshotFlow { list.layoutInfo.let { info ->
                Triple(info.totalItemsCount, info.visibleItemsInfo.lastOrNull()?.size, info.viewportEndOffset)
            } }.distinctUntilChanged().collect {
                if (followTail && !chat.loading) {
                    automaticScroll = true
                    try {
                        val total = list.layoutInfo.totalItemsCount
                        // One clamped jump to the very end. Scrolling to the item's top and then
                        // down by its height showed an intermediate frame on every growth (jitter).
                        if (total > 0) list.scrollToItem(total - 1, Int.MAX_VALUE)
                    } finally { automaticScroll = false }
                }
            }
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (chat.loading) item("loading") { Text(tr(S.loading_chat), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            if (chat.nextCursor != null) item("older") {
                TextButton(onClick = { followTail = false; vm.loadOlder() }, enabled = !chat.loadingOlder,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (chat.loadingOlder) tr(S.loading) else countLabel(R.plurals.load_older, chat.olderCount)) }
            }
            if (!chat.loading && chat.messages.isEmpty() && chat.live == null) item("empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(tr(S.empty_chat), style = MaterialTheme.typography.headlineLarge)
                    Text(tr(S.empty_chat_hint), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(chat.messages, key = { it.id }, contentType = { it.role }) { message ->
                MessageView(message, modelLabel = message.model?.let { model -> state.agents.find { model in it.models }?.label(model) ?: model },
                    canFork = chat.canFork,
                    onRetry = if (message.role == "assistant" && message.id == chat.messages.lastOrNull { it.role == "assistant" }?.id) ({ vm.retry(message.id) }) else null,
                    onEdit = if (message.role == "user" && message.id == chat.messages.lastOrNull { it.role == "user" }?.id) ({ text -> vm.edit(message.id, text) }) else null)
            }
            if (chat.live != null) item("live-${chat.live.runId}") {
                LiveMessage(vm, (chat.liveModel ?: chat.conversation.choice.model).takeIf { it.isNotBlank() }?.let { model ->
                    state.agents.find { model in it.models }?.label(model) ?: model
                }, chat.connection)
            }
            if (chat.error != null) item("error") { ErrorBlock(chat.error, vm::reload, tr(S.reconnect)) }
        }
        if (!followTail && availableHeight >= 280.dp) TextButton({ followTail = true }, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) {
            AppIcon(R.drawable.aw_down); Text(tr(S.latest_messages))
        }
        LaunchedEffect(followTail) {
            if (followTail && list.layoutInfo.totalItemsCount > 0) {
                automaticScroll = true
                try { list.scrollToItem(list.layoutInfo.totalItemsCount - 1, Int.MAX_VALUE) } finally { automaticScroll = false }
            }
        }
    }
    key(chat.conversation.id) {
        Composer(chat, state, vm, (availableHeight * .55f).coerceAtLeast(136.dp), onModels)
    }
}

@Composable
private fun LiveMessage(vm: AgentViewModel, label: String?, connection: Connection?) {
    val turn by vm.liveTurn.collectAsStateWithLifecycle()
    turn?.let { MessageView(ChatMessage("live-${it.runId}", "assistant", it.blocks, usage = it.usage),
        live = !it.done || it.revealing, modelLabel = label, turn = it, connection = connection) }
}

@Composable
private fun Composer(chat: ChatState, state: ClientState, vm: AgentViewModel, maxHeight: Dp, onModels: () -> Unit) {
    val agent = state.agents.find { it.id == state.choice.agent }
    var projectsOpen by remember { mutableStateOf(false) }
    if (projectsOpen) ProjectSheet(state, vm) { projectsOpen = false }
    val id = chat.conversation.id
    var queueOpen by rememberSaveable(id) { mutableStateOf(false) }
    val compactActions = LocalDensity.current.fontScale > 1.3f
    val showQueue = chat.queueUncertain || (chat.running && chat.hasDraft)
    if (chat.conversation.nativeControl) {
        Text(tr(S.desktop_controlled), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        return
    }
    ComposerSurface(maxHeight, actions = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AttachmentPicker(chat, agent?.supportsImages == true, vm)
            ComposerChip(agent?.label(state.choice.model)?.let(::compactModelLabel) ?: tr(S.choose_model),
                onModels, Modifier.weight(1f), selected = true)
            if (chat.running) {
                TextButton(onClick = vm::stop, enabled = !chat.controlBusy && !chat.stopRequested && chat.controlId != null,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    if (compactActions) AppIcon(R.drawable.aw_stop, tr(S.stop)) else Text(tr(S.stop_short))
                }
            }
            if (showQueue) {
                Button(onClick = vm::queue, enabled = !chat.controlBusy && !chat.attachmentLoading,
                    contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    if (chat.queueUncertain) AppIcon(R.drawable.aw_refresh, tr(S.check_queue))
                    else if (compactActions) AppIcon(R.drawable.aw_queue, tr(S.queue))
                    else Text(tr(S.queue_short))
                }
            } else if (!chat.running) {
                FilledIconButton(onClick = vm::send,
                    enabled = chat.canSend && chat.hasDraft && agent?.available == true && !state.creating,
                    modifier = Modifier.size(48.dp)) { AppIcon(R.drawable.aw_send, tr(S.send)) }
            }
        }
    }) {
        if (chat.queued.isNotEmpty()) {
            TextButton(onClick = { queueOpen = !queueOpen }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(tr(S.queue_count, chat.queued.size))
                AppIcon(R.drawable.aw_down, tr(if (queueOpen) S.collapse else S.details))
            }
            if (queueOpen) chat.queued.forEachIndexed { index, item ->
                Text("${index + 1}. ${item.text}", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (chat.pendingQueue != null) Text(tr(if (chat.queueUncertain) S.queue_uncertain else S.queue_adding),
            Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
        if (chat.queuePaused) Row(Modifier.padding(start = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(S.queue_paused), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(vm::resumeQueue, enabled = !chat.running && !chat.controlBusy && chat.queued.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) { Text(tr(S.resume_queue)) }
        }
        if (chat.connection in listOf(Connection.CONNECTING, Connection.RECONNECTING) || chat.stopRequested) Text(tr(when {
            chat.stopRequested -> S.stop_requested; chat.connection == Connection.CONNECTING -> S.connecting; else -> S.reconnecting
        }), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
        if (chat.messages.isEmpty() && !chat.running && !chat.loading) ComposerChip(chat.conversation.project ?: tr(S.default_project),
            { projectsOpen = true }, Modifier.widthIn(max = 280.dp))
        if (state.creating) Text(tr(S.loading), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
        AttachmentChips(chat, vm)
        val messageDescription = tr(S.message)
        TextField(chat.draft, vm::draft, Modifier.fillMaxWidth().heightIn(min = 56.dp, max = 140.dp).semantics { contentDescription = messageDescription },
            placeholder = { Text(tr(if (chat.running) S.followup_hint else S.message_hint)) }, maxLines = 5,
            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))

    }
}

@Composable
internal fun ModelSheet(agents: List<Agent>, choice: ModelChoice, onChoice: (ModelChoice) -> Unit, onRefresh: () -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(S.model_settings), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ActionIcon(R.drawable.aw_check, tr(S.done), onClick = onClose)
            }
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item("controls") {
                    val agent = agents.find { it.id == choice.agent }
                    if (agent?.supportsEffort == true) {
                        Text(tr(S.effort), style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(listOf("default") + (agent.effortLevels[choice.model] ?: listOf("low", "medium", "high", "xhigh", "max"))) { value ->
                                FilterChip((choice.effort ?: "default") == value, { onChoice(choice.copy(effort = value.takeUnless { it == "default" })) },
                                    label = { Text(effortLabel(value)) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                    Text(tr(S.permission), style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf("auto", "plan", "full")) { permission -> FilterChip(choice.permission == permission,
                            { onChoice(choice.copy(permission = permission)) }, label = { Text(permissionLabel(permission)) }, modifier = Modifier.heightIn(min = 48.dp)) }
                    }
                    Text(tr(when { choice.permission == "full" -> S.permission_full_hint; choice.permission == "plan" -> S.permission_plan_hint
                        choice.agent == "grok" -> S.permission_grok_hint; else -> S.permission_auto_hint }), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                }
                if (agents.isEmpty()) item { TextButton(onRefresh, Modifier.heightIn(min = 48.dp)) { Text(tr(S.refresh)) } }
                agents.filter { it.enabled }.forEach { agent ->
                    item("agent-${agent.id}") { Text(agent.name, Modifier.padding(top = 12.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(agent.models, key = { "${agent.id}-$it" }) { model ->
                        ChoiceRow(agent.label(model), choice.agent == agent.id && choice.model == model, agent.available,
                            if (!agent.available) tr(S.model_unavailable) else modelHint(agent, model)) {
                            val efforts = agent.effortLevels[model]
                            onChoice(choice.copy(agent = agent.id, model = model, effort = choice.effort.takeIf { agent.supportsEffort && (efforts == null || it in efforts) }))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChoiceRow(title: String, selected: Boolean, enabled: Boolean = true, subtitle: String? = null, onClick: () -> Unit) {
    Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, onClick = null, enabled = enabled)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
