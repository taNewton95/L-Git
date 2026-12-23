package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import kotlinx.coroutines.delay
import legit.app.state.GitHubState
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.github.Issue
import legit.core.github.IssueDetails
import legit.core.github.IssueState
import legit.core.github.Mention
import legit.core.github.findMentions
import kotlin.math.roundToInt

/** Text from a commit message. In a repository on GitHub, `#12` opens that issue and says what it is when hovered. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun MessageText(
    gitHub: GitHubState,
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyles.body,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    isOneLine: Boolean = false,
) {
    val home = gitHub.name
    val mentions = remember(text, home) { home?.let { findMentions(text, it) }.orEmpty() }

    if (mentions.isEmpty()) {
        if (isOneLine) LineText(text, modifier, style, color, fontWeight)
        else Text(text, modifier, color = color, style = style, fontWeight = fontWeight)
        return
    }

    val colours = LegitTheme.colours
    val linked = remember(text, mentions, colours) {
        val look = TextLinkStyles(
            SpanStyle(color = colours.primary), hoveredStyle = SpanStyle(textDecoration = TextDecoration.Underline),
        )

        buildAnnotatedString {
            append(text)
            mentions.forEach {
                addLink(LinkAnnotation.Url(it.repository.issueAddress(it.number), look), it.range.first, it.range.last + 1)
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var pointer by remember { mutableStateOf<Offset?>(null) }
    val over = pointer?.let { at -> mentions.find { layout?.isOver(it, at) == true } }

    TooltipArea(
        tooltip = { if (isOneLine && over == null && layout?.hasVisualOverflow == true) Tip(text) },
        modifier = modifier,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 18.dp)),
    ) {
        Box(
            Modifier.onPointerEvent(PointerEventType.Enter) { pointer = it.changes.first().position }
                .onPointerEvent(PointerEventType.Move) { pointer = it.changes.first().position }
                .onPointerEvent(PointerEventType.Exit) { pointer = null },
        ) {
            Text(
                linked, color = color, style = style, fontWeight = fontWeight,
                maxLines = if (isOneLine) 1 else Int.MAX_VALUE, softWrap = !isOneLine,
                overflow = if (isOneLine) TextOverflow.Ellipsis else TextOverflow.Clip,
                onTextLayout = { layout = it },
            )
            Box(Modifier.matchParentSize()) { IssueCardFor(gitHub, over, layout) }
        }
    }
}

private fun TextLayoutResult.isOver(mention: Mention, at: Offset): Boolean = mention.range.any { index ->
    index < layoutInput.text.length && getBoundingBox(index).contains(at)
}

/** Shows a card for the mention under the pointer, which stays while the pointer is on the card itself. */
@Composable
private fun IssueCardFor(gitHub: GitHubState, over: Mention?, layout: TextLayoutResult?) {
    val card = remember { MutableInteractionSource() }
    val isOverCard by card.collectIsHoveredAsState()
    var shown by remember { mutableStateOf<Mention?>(null) }

    LaunchedEffect(over, isOverCard) {
        if (over != null) {
            gitHub.lookUp(over.repository, over.number)
            if (over != shown) {
                delay(350)
                shown = over
            }
        } else if (!isOverCard) {
            delay(200)
            shown = null
        }
    }

    val mention = shown ?: return
    val details = gitHub.find(mention.repository, mention.number) ?: return
    val bounds = layout?.takeIf { mention.range.first < it.layoutInput.text.length }?.getBoundingBox(mention.range.first) ?: return
    val height = with(LocalDensity.current) { bounds.height.toDp() }

    Box(Modifier.offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }.size(1.dp, height)) {
        Popup(popupPositionProvider = remember { BelowAnchor(gap = 4) }) {
            // The message can be selected, but that can't reach from it into a popup.
            DisableSelection {
                IssueCard(details, "${mention.repository}".takeIf { mention.repository != gitHub.name }, Modifier.hoverable(card))
            }
        }
    }
}

@Composable
private fun IssueCard(issue: IssueDetails, repository: String?, modifier: Modifier) {
    val colours = LegitTheme.colours
    val (name, colour) = when (issue.state) {
        IssueState.Open -> "Open" to colours.statusAdded
        IssueState.Closed -> "Closed" to colours.statusDeleted
        IssueState.Merged -> "Merged" to colours.merged
        IssueState.Draft -> "Draft" to colours.dim
    }

    Surface(
        modifier.width(360.dp).border(1.dp, colours.line, RoundedCornerShape(8.dp)),
        shape = RoundedCornerShape(8.dp), color = colours.raised, contentColor = colours.text, shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.background(colour, CircleShape).padding(start = 6.dp, end = 9.dp, top = 2.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val icon = if (issue.isPullRequest) Icons.Merge else Icons.Issue

                    Icon(icon, null, Modifier.size(14.dp), tint = colours.onStatus)
                    Text(name, color = colours.onStatus, style = TextStyles.small, fontWeight = FontWeight.Medium)
                }
                LineText(
                    "${if (issue.isPullRequest) "Pull request" else "Issue"} #${issue.number}" + repository?.let { " in $it" }.orEmpty(),
                    color = colours.dim, style = TextStyles.small,
                )
            }
            Text(issue.title, style = TextStyles.body, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            LineText("Opened by ${issue.author} on ${dayOf(issue.time)}", color = colours.dim, style = TextStyles.small)
        }
    }
}

/** What to offer for [query], with the issue that has it as its number first, and then the one the branch is for. */
fun suggestIssues(issues: List<Issue>, query: String, branchIssue: Int?): List<Issue> = issues
    .filter { "${it.number}".startsWith(query) || it.title.contains(query, ignoreCase = true) }
    .sortedWith(compareBy({ "${it.number}" != query }, { it.number != branchIssue }))
    .take(30)

/** The issues to pick from. An [index] of -1 has none of them chosen yet. */
@Composable
fun IssueList(issues: List<Issue>, index: Int, branchIssue: Int?, onPick: (Issue) -> Unit) {
    val colours = LegitTheme.colours
    val list = rememberLazyListState()

    LaunchedEffect(index) {
        val visible = list.layoutInfo.visibleItemsInfo

        if (visible.none { it.index == index && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset }) {
            list.scrollToItem(maxOf(0, index - 2))
        }
    }

    Surface(
        Modifier.width(336.dp).border(1.dp, colours.line, RoundedCornerShape(8.dp)),
        shape = RoundedCornerShape(8.dp), color = colours.raised, contentColor = colours.text, shadowElevation = 6.dp,
    ) {
        Box(Modifier.heightIn(max = 236.dp).padding(vertical = 6.dp)) {
            LazyColumn(state = list) {
                itemsIndexed(issues, key = { _, it -> it.number }) { at, issue ->
                    Row(
                        Modifier.fillMaxWidth().height(32.dp)
                            .then(if (at == index) Modifier.background(colours.selected) else Modifier)
                            .clickable { onPick(issue) }.padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("#${issue.number}", color = colours.dim, style = TextStyles.body)
                        LineText(issue.title, Modifier.weight(1f))
                        if (issue.number == branchIssue) Text("This branch", color = colours.dim, style = TextStyles.small)
                    }
                }
            }
            Box(Modifier.matchParentSize()) { ListScrollbar(list) }
        }
    }
}
