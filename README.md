# LéGit

A desktop Git client built around a commit graph, for Linux, Windows and macOS. It works with any Git host, and runs the
`git` you already have installed, so your settings, sign-ins and hooks all apply.

> [!WARNING]
> This software is written and maintained entirely by [Claude](https://claude.com/claude-code), an AI model developed by
> Anthropic. The code has not been independently reviewed by a human developer. It is provided as is, without warranty of any
> kind, and is used at your own risk. Ensure that important work is backed up or pushed to a remote before using it.

## What it does

- A graph of every branch, tag and stash, with search
- Commit details, and the files each one changed
- Uncommitted changes, split into staged and unstaged
- What changed in a file, with the exact words that differ picked out, and changes to spacing hidden if you like
- Staging by file, hunk or line, by clicking the line numbers
- Committing, with your own hooks and signing. If a hook stops a commit you see why, and keep the message
- Fetch, pull and push, for any branch without switching to it. New commits are checked for every few minutes
- Switching branch with unfinished changes: leave them there until you come back, or bring them with you
- Branches, stashes and tags in a filterable tree, with how far each branch is ahead or behind
- Right-click menus for making, renaming, merging, rebasing and deleting branches, tagging, cherry-picking, reverting and
  resetting. Anything that can't be undone asks first
- Squashing commits that haven't been pushed yet: Shift-click to select several in a row, wherever they are on the branch.
  Your files and unfinished changes are left alone
- Hiding branches and tags from the graph with the eye beside each one, or showing only one along with the main branch and
  the one you're on. It's remembered for each repository
- Stashing, and discarding changes to one file or all of them
- An editor for conflicts, with both sides next to each other and the result underneath. Take whole conflicts or single
  lines from either side, or type in the result
- Hover over a branch's label or line to pick it out of the graph, or double-click its label to switch to it. Labels slide
  to their new commit, unless your computer is set to show less movement
- Cloning, and a list of your repositories which picks up new ones in the folders you add. The last five you had open
  are at the top, and any with uncommitted changes have a dot. Right-click one to copy its path or show it in
  your file manager
- Panels you can resize by dragging the gaps between them
- Light and dark themes

For repositories on GitHub, `#123` in a message links to that issue or pull request, and a branch's right-click menu can
create a pull request, pushing the branch first if it needs to. If you also have the
[GitHub CLI](https://cli.github.com) installed and signed in:

- Hovering over a link says what it is, and whether it's open, closed or merged
- Typing `#` in a commit message lists the open issues
- Cloning suggests your own repositories by name

## Building it

You need Git (2.40 or newer works best) and a JDK, 17 or newer, to start Gradle. Gradle downloads anything else, including the JDK it builds with.

Run it:

```bash
./gradlew :app:run
```

Run it with changes to the code showing up as you save them:

```bash
./gradlew :app:hotRun --auto
```

Run the tests:

```bash
./gradlew check
```

Build an installer for the computer you're on, into `app/build/compose/binaries`:

```bash
./gradlew :app:packageDistributionForCurrentOS
```

## Releasing it

On GitHub, open **Actions**, choose **Release** and press **Run workflow**. It runs the tests, builds the Linux installer,
commits the new version to `main` with a tag, and publishes a release with the installer attached. Pull afterwards to get
the new version's commit.

[semantic-release](https://semantic-release.gitbook.io) decides the version from the commits since the last tag: a breaking
change (`feat!:`) raises the first part, `feat:` the second, and `fix:`, `perf:` or `style:` the third. If there are none of
those, it stops without releasing anything. It's set up in `.releaserc.yml`.

## How it's laid out

| Module | What's in it |
| --- | --- |
| `core` | Running Git, reading what it says and laying out the graph. It has no interface, so it's quick to test. |
| `app` | The window, written with Compose Multiplatform and Material 3. |

Settings are kept in `legit/settings.properties`, in your system's usual place for them: `~/.config` on Linux,
`%APPDATA%` on Windows and `~/Library/Application Support` on macOS.
