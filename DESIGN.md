# AgentWeb Android layout

Keep the conversation, the active task and the next available action legible.
Use [Material 3 canonical layouts](https://m3.material.io/foundations/layout/canonical-examples/overview)
for structure and [Apple HIG layout](https://developer.apple.com/design/human-interface-guidelines/layout)
for visual hierarchy, grouping, large text and progressive disclosure.

## Windows and navigation

Measure available space in dp after system bars and cutouts, before the IME.
Use the existing Compose Material 3 components and PanePolicy. Window changes
must preserve the selected conversation and must never send, resume or stop a job.

| Window | Presentation |
| --- | --- |
| Below 600 dp | Bottom navigation on top-level screens. Open one detail at a time. |
| 600–839 dp | Navigation rail and one content pane. |
| 840–1199 dp | Keep the 288 dp list beside the selected conversation or Claude session. |
| 1200 dp and up | Add a 280 dp inspector for the current conversation. |

Below 480 dp high, keep a single content pane. Below 320 dp high, omit the rail.
Above 1.3× font scale, move the split and inspector thresholds to 1000 and 1440 dp.
Constrain long conversation lines to an 840 dp pane and settings to 680 dp.
Use the existing light and dark olive palette, warm surfaces, working accent and
MaterialTheme typography. Use 16 dp content margins, 8–12 dp related spacing
and 48 dp primary touch targets. Give controls accessible names in English and Chinese.

## Conversation

- Prioritize the answer. Fold execution steps, tool output and token usage.
  Keep failure counts visible. Tool output previews are limited to 4,000 characters.
  The inspector summarizes the latest twelve tools, including available diffs.
- Keep the action row outside scrolling content. An idle draft can be sent.
  During a run, Stop and Queue are separate actions. Unknown delivery must query
  the existing queue request. A paused queue resumes only on explicit action.
  Preserve desktop control and existing server checks.
- Keep per-conversation drafts and attachments under their existing owner.
  Remember up to 40 reading anchors in the current composition. Restore a message
  by ID and offset when it is in the loaded page. Fall back to the latest message
  if an older page has been unloaded. Never replay requests to restore the view.

## Creation and settings

Use an adaptive grid with 136 dp minimum cells. Fit media without cropping.
Show status and progress on active items. Present the selected job in a sheet
on small windows and a side pane on wide ones. Display available safe generation
parameters. Keep advanced server configuration behind an explicit disclosure.

## Acceptance on a local Android host

1. Run the preview script described in AGENTS.md. Verify the preview label and ID.
   Check cold launch and the language and appearance dialogs in both themes.
2. On a phone, type a multiline draft, attach an expendable file, open the keyboard
   and switch conversations. Confirm the controls stay reachable and the draft
   and reading position return to the correct conversation.
3. With a test run, inspect tool details, queue a follow-up, stop the test run
   and check paused and uncertain states. Verify that reconnect never duplicates a send.
4. Use Android Studio previews, a resizable emulator or an existing tablet to
   check 599/600, 839/840 and 1199/1200 dp. Include short landscape and 1.5× text.
   Do not force resolution or density on a personal phone.
5. Check Claude read-only history and linked sessions, back behavior, long project
   names, empty lists, portrait and wide media, detail dismissal and error states.
6. Record build results and observed visual issues separately from untested cases.

## Rollback

The original app stays installed. Open it to return to the prior UI. For source
rollback before merge, switch to the original checkout or close the review branch.
The initial base was `b121abc2841322c90327ef8f5d9205fafad7f5c0`. After merge, revert
the merge or squash commit through GitHub. Avoid resetting unrelated local work.
