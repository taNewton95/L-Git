package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import legit.app.state.AppState
import legit.app.state.RepositoryView
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.Commit
import legit.core.git.LeftChanges
import legit.core.git.Ref

private class Entry(
    val key: String,
    val name: String,
    val icon: ImageVector,
    val hash: String,
    val isCurrent: Boolean = false,
    /** A branch or tag. */
    val ref: Ref? = null,
    val stash: Commit? = null,
    val left: LeftChanges? = null,
    val isHidden: Boolean = false,
)

private class Section(val title: String, val entries: List<Entry>) {
    val refs: List<Ref> = entries.mapNotNull { it.ref }

    /** Null when there's nothing here that could be hidden. */
    val isHidden: Boolean? = entries.filter { it.ref != null && !it.isCurrent }.takeIf { it.isNotEmpty() }?.all { it.isHidden }
}

/** Every branch, stash and tag. Clicking one finds it in the graph. */
@Composable
fun BranchTree(state: AppState, view: RepositoryView) {
    val sections = remember(view) { sectionsOf(view) }
    var filter by remember(state.repository) { mutableStateOf("") }
    val list = rememberLazyListState()

    Column {
        TextBox(
            value = filter,
            onValueChange = { filter = it },
            hint = "Filter branches and tags",
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp).fillMaxWidth().height(36.dp),
            fieldModifier = Modifier.padding(horizontal = 14.dp),
        )

        Box(Modifier.weight(1f)) {
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = 10.dp)) {
                sections.forEach { section ->
                    val shown = section.entries.filter { it.name.contains(filter.trim(), ignoreCase = true) }

                    if (shown.isNotEmpty() || (filter.isBlank() && section.title == LOCAL)) {
                        // Typing a filter opens everything, so nothing that matches is hidden.
                        section(state, section, shown, isOpen = filter.isNotBlank() || section.title !in state.collapsed) {
                            state.toggleList(section.title)
                        }
                    }
                }
            }
            ListScrollbar(list)
        }
    }
}

private const val LOCAL = "Local"

private fun sectionsOf(view: RepositoryView): List<Section> = buildList {
    add(
        Section(
            LOCAL,
            view.locals.map {
                Entry(
                    "local/${it.name}", it.name, Icons.Branch, it.hash,
                    isCurrent = it == view.current, ref = it, left = view.snapshot.left[it.name],
                    isHidden = it in view.hidden,
                )
            },
        ),
    )
    view.remotes.forEach { (remote, refs) ->
        add(Section("Remote: $remote", refs.map {
            Entry("remote/$remote/${it.name}", it.name, Icons.Cloud, it.hash, ref = it, isHidden = it in view.hidden)
        }))
    }
    add(
        Section(
            "Stashes",
            view.stashes.map {
                Entry("stash/${it.hash}", it.subject.substringAfter(": "), Icons.Stash, it.hash, stash = it)
            },
        ),
    )
    add(
        Section(
            "Tags",
            view.tags.map { Entry("tag/${it.name}", it.name, Icons.Tag, it.hash, ref = it, isHidden = it in view.hidden) },
        ),
    )
}

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.section(
    state: AppState,
    section: Section,
    entries: List<Entry>,
    isOpen: Boolean,
    onToggle: () -> Unit,
) {
    stickyHeader(key = section.title) {
        SectionHeader(section, entries.size, isOpen, onToggle) { state.setHidden(section.refs, it) }
    }

    if (isOpen) {
        item { Box(Modifier.height(4.dp)) }
        items(entries, key = { it.key }) { entry ->
            MenuArea(
                menu = {
                    entry.ref?.let { RefMenu(state, it) }
                    entry.stash?.let { StashMenu(state, it) }
                },
            ) {
                EntryRow(
                    entry,
                    onClick = { state.select(entry.hash, reveal = true) },
                    onHide = { isHidden -> entry.ref?.let { state.setHidden(it, isHidden) } },
                    onDoubleClick = { entry.ref?.takeIf { it.isBranch }?.let { state.branches.switchTo(it) } },
                )
            }
        }
        item { Box(Modifier.height(10.dp)) }
    } else {
        item { Box(Modifier.height(1.dp)) }
    }
}

@Composable
private fun SectionHeader(section: Section, count: Int, isOpen: Boolean, onToggle: () -> Unit, onHide: (Boolean) -> Unit) {
    val colours = LegitTheme.colours
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()

    Row(
        Modifier.fillMaxWidth().height(34.dp).background(colours.raised).hoverable(interactions).clickable(onClick = onToggle)
            .padding(start = 10.dp, end = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (isOpen) Icons.ChevronDown else Icons.ChevronRight, null, Modifier.size(18.dp), tint = colours.dim)
        LineText(section.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text("$count", color = colours.dim, style = TextStyles.small, fontWeight = FontWeight.Medium)
        Eye(section.title, section.isHidden, isHovered, onHide)
    }
}

/** Hides or shows something in the graph. Its place is kept when it isn't there, so nothing moves when it appears. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Eye(name: String, isHidden: Boolean?, isHovered: Boolean, onHide: (Boolean) -> Unit) {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        if (isHidden == true || (isHidden == false && isHovered)) {
            TooltipArea(tooltip = { Tip(if (isHidden) "Show in graph" else "Hide from graph") }) {
                Icon(
                    if (isHidden) Icons.Hidden else Icons.Shown,
                    if (isHidden) "Show $name" else "Hide $name",
                    Modifier.size(20.dp).clip(CircleShape).clickable(role = Role.Button) { onHide(!isHidden) }.padding(2.dp),
                    tint = LegitTheme.colours.dim,
                )
            }
        }
    }
}

@Composable
private fun EntryRow(entry: Entry, onClick: () -> Unit, onHide: (Boolean) -> Unit, onDoubleClick: () -> Unit) {
    val colours = LegitTheme.colours
    val doubleClickTime = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var clicked by remember { mutableStateOf<TimeMark?>(null) }
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    val faded = if (entry.isHidden) Modifier.alpha(0.5f) else Modifier

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(28.dp).clip(CircleShape).hoverable(interactions)
            .clickable {
                // Waiting to see if there's a second click would make every first one slow.
                val isDouble = clicked?.let { it.elapsedNow().inWholeMilliseconds < doubleClickTime } == true

                clicked = if (isDouble) null else TimeSource.Monotonic.markNow()
                if (isDouble) onDoubleClick() else onClick()
            }.padding(start = 22.dp, end = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(entry.icon, null, faded.size(17.dp), tint = colours.dim)
        LineText(entry.name, faded.weight(1f), fontWeight = if (entry.isCurrent) FontWeight.Bold else null)
        BranchStatus(entry.ref?.tracking, entry.left)
        if (entry.ref != null) Eye(entry.name, entry.isHidden.takeIf { !entry.isCurrent }, isHovered, onHide)
    }
}
