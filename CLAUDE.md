# CLAUDE.md

Guidance for Claude Code when working in this repository.

LéGit is a desktop Git client in Kotlin and Compose Multiplatform, built around a commit graph. See `README.md` for what
it does. Write the name "LéGit" in anything people read, and `legit` in code, commands and file names.

## Commands

```bash
./gradlew check                                         # All tests
./gradlew :core:test --tests "*.GraphTest"              # One test class
./gradlew :app:run                                      # Start the app
./gradlew :app:hotRun --auto                            # Start it with hot reload
```

If `java` isn't on the path, set `JAVA_HOME` for the command. Android Studio's own JDK (`jbr` in its folder) will do.

Set `XDG_CONFIG_HOME` to a temporary folder when starting the app to try something, so the user's own settings are left
alone.

Some tests do nothing unless they're asked to, and are the best check after changing the graph, staging or the interface:

```bash
# Reads real repositories, checks the graph's order, and compares the lines counted in each file with Git's own count
LEGIT_TEST_REPOS=/path/one:/path/two ./gradlew :core:test --tests "*.RealRepositoryTest"

# Rebuilds real commits by staging them hunk by hunk, in copies, for up to 30 seconds
LEGIT_TEST_REPOS=/path/one:/path/two ./gradlew :core:test --tests "*.RandomStagingTest"

# Draws the app in both themes as PNGs. Look at them after any change to the interface. LEGIT_SCREENSHOT_COMMIT picks a commit
LEGIT_SCREENSHOTS=/existing/folder LEGIT_SCREENSHOT_REPO=/path/one ./gradlew :app:test --tests "*.ScreenshotTest"
```

Never commit those pictures: they show whatever is in the repository they were taken from.

## Structure

- **`core`** has no interface code.
  - `git/Git.kt` is the only place that runs `git`, using `Process.kt`. `Repository` is the API on top of it, and
    `Parsing.kt` reads the output.
  - `git/Staging.kt` stages and unstages. For part of a file, `diff/Pick.kt` works out what the staged file should hold and
    that's written straight to Git's index, rather than making a patch for `git apply`.
  - `git/Branches.kt` fetches, pulls, pushes and switches. Changes left on a branch go in an ordinary stash whose name ends
    `Unfinished changes left on <branch>`, with the commit message in its body, so other Git tools can still get at them.
  - `git/Operations.kt` merges, rebases, cherry-picks and reverts, and finishes or aborts whichever of those is half done.
    `Conflicts.kt` reads a conflicted file as parts that are the same and parts that clash, and `Choice.kt` is what's been
    picked for one clash. Stashes put back with conflicts are marked in `.git/legit-stash`, as Git keeps no note of its own.
  - `git/History.kt` has tags, resetting and squashing, `Stashes.kt` stashes, and `Clone.kt` cloning. Squashing makes the
    commits again with `git commit-tree` and then moves the branch, so files and what's staged are never touched.
  - `github/` asks the GitHub CLI for issues and repositories, and finds `#123` in text.
  - `diff/` reads the patch for one file, marks the words that differ, and picks out code to colour. `Repository.readDiff`
    is the way in.
  - `graph/Graph.kt` gives each commit a lane and the pieces of line in its row. It knows nothing about Git or drawing.
- **`app`**
  - `state/AppState.kt` holds what's open and selected. Composables read it and call its functions; they never run Git.
  - `state/BranchState.kt` does the same for syncing and switching, one at a time, and fetches quietly every few minutes.
  - `state/ActionState.kt` has everything in the menus, and the question being asked (`Ask`) when one needs answering.
    `ConflictState.kt` is behind the conflict editor, `CloneState.kt` cloning, and `GitHubState.kt` the GitHub extras.
  - `state/LabelMoves.kt` compares two views to find labels that have moved, which `ui/GraphPanel.kt` then slides.
  - `state/RepositoryView.kt` works out everything the screen needs from one `Snapshot`, off the main thread. `DiffView.kt`
    does the same for one file's changes. `Hidden.kt` is which branches and tags are left out of the graph.
  - `theme/` has the colours, text sizes and icons. `ui/` has one file for each part of the window.

## Conventions

- Public libraries only. Don't add private packages, or copy code from other projects.
- Versions go in `gradle/libs.versions.toml`.
- Ask Git for output made for programs: `-z` or explicit formats, never text meant for people. File names can hold
  spaces, quotes and new lines.
- Reading must never change the repository or take a lock, which is why `Git` sets `GIT_OPTIONAL_LOCKS=0`.
- Changing it goes through `AppState.write`, which does one thing at a time and then reads everything again.
- Merging, rebasing, pulling, cherry-picking, reverting and applying a stash can stop with conflicts, and the conflict
  editor opens by itself. Anything else that could conflict is checked first, or undone if Git can't say beforehand. It
  throws a `RefusedException` naming the files, and leaves everything as it was.
- Never force a push, and only drop a stash once it's been put back.
- Anything that loses work for good asks first, with `Ask.Confirm`, and says exactly what goes.
- Nothing about GitHub may be needed. Without the GitHub CLI, or for another host, `core/github` finds nothing and the
  extras aren't shown. Never report its errors. Tests use a script that stands in for `gh`, and must never reach GitHub.
- A fetch nobody asked for must never ask for a password.
- Staging never touches the user's files. It checks that a file is still as it was shown before staging part of it, and
  handles its text as ISO-8859-1 so that every byte survives.
- `java.nio.file.Path` is itself a list of names, so `paths + path` adds each name. Use `plusElement` and `minusElement`.
- Tests of the window extend `UiTest`, which shows the app with a throwaway repository.
- Inside a popup, `LocalUriHandler` and `LocalClipboard` are the computer's own, even when a test provides others. Never
  click something there that uses them, or it opens the real browser.
- Tests that need a repository make one with `TestRepository`, which runs the real `git` in a temporary folder.
- Every test has three `run { }` blocks, commented `// 1. Setup`, `// 2. Test` and `// 3. Assert`, all kept even when
  empty. Values used across them are declared above with their type.
- Commit messages follow Conventional Commits. The subject of a `fix:` says what was wrong, not what changed.

## Design

These were settled with the user over many mockups, so don't change them without asking.

- Three rounded panels: branch tree, graph and details. The graph is the main feature.
- Pastel colours are only for the graph and its labels. Dots are plain: hollow for a merge, square for a stash, dashed for
  uncommitted changes. No initials or avatars.
- A branch and its copy on the remote share a label when they're at the same commit. Other labels are behind a "+1" that
  lists them all when hovered.
- Hiding a branch only changes what's drawn, and hides its copy on the remote too. The current branch always shows. Hidden
  ones stay in the tree, faded, and nothing in the tree moves.
- File statuses are symbols on solid colours: `+` added, `−` deleted, `~` changed, `>` renamed, `!` conflicted.
- Text is in Noto Sans and code in Noto Sans Mono. Both come with the app, in `resources/fonts`, so it looks the same on
  every computer. Never use `FontFamily.Default` or `Monospace`, which differ between them.
- Text that's cut short shows in full when hovered, so use `LineText` for anything that might not fit.
- Everything works with any Git host. GitHub features are extras that simply don't appear when they aren't available.
- Every diff uses one style, for new files as well as changed ones, in a single column.
- Staging a hunk includes any changes to spacing that are hidden in it.
- Switching branch with unfinished changes asks whether to leave them or bring them. Ones left come back by themselves,
  with their staging and commit message, and the branch shows how many files are waiting until then.
- A commit message stays while looking at other things, and when a commit fails.
- Shift-clicking selects a run of commits along one line of the graph, which can be squashed if none are pushed.
- Left out on purpose: a terminal, undo and redo, amending the last commit, an issues panel, side-by-side diffs.
- Wording is plain and short, and says what will happen, such as "Commit 3 files to main".
