package legit.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import legit.core.git.CloneProgress
import legit.core.git.GitException
import legit.core.git.RefusedException
import legit.core.git.clone
import java.io.IOException
import java.nio.file.Path

/** What's been filled in so far. An empty [name] follows the address. */
data class CloneForm(val address: String = "", val folder: String = "", val name: String = "")

/** Copying a repository from somewhere else onto this computer. */
class CloneState(private val state: AppState, private val scope: CoroutineScope) {

    /** The form, when it's open. */
    var form by mutableStateOf<CloneForm?>(null)
        private set

    /** The folder being made, while it is. */
    var target by mutableStateOf<Path?>(null)
        private set

    var progress by mutableStateOf<CloneProgress?>(null)
        private set

    private var job: Job? = null

    /** Opens the form, saving next to the repository that's open or in the first folder that's listed. */
    fun ask(address: String = "") {
        val folder = state.settings.folders.firstOrNull() ?: state.repository?.root?.parent
            ?: Path.of(System.getProperty("user.home"))

        form = CloneForm(address, folder.display())
    }

    fun change(form: CloneForm) {
        this.form = form
    }

    fun close() {
        form = null
    }

    fun start(address: String, folder: Path) {
        val filled = form

        form = null
        target = folder
        progress = null
        job = scope.launch {
            try {
                clone(address, folder) { progress = it }
                // It can't be cancelled any more.
                target = null
                state.openCloned(folder)
            } catch (e: GitException) {
                fail(filled, signInNote(e.message.orEmpty()), e.message.orEmpty())
            } catch (e: RefusedException) {
                fail(filled, null, e.message.orEmpty())
            } catch (e: IOException) {
                fail(filled, "The folder couldn't be made.", e.message.orEmpty())
            } finally {
                target = null
            }
        }
    }

    /** Leaves the form open behind the explanation, so that only what was wrong needs changing. */
    private fun fail(filled: CloneForm?, note: String?, details: String) {
        form = filled
        state.failure = Failure("The repository wasn't cloned", note, details)
    }

    fun cancel() {
        val folder = target ?: return

        job?.cancel()
        state.message = "Cancelled. Nothing was left in ${folder.parent.display()}."
    }
}
