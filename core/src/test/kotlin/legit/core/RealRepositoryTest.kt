package legit.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import legit.core.git.ChangeSet
import legit.core.git.Repository
import legit.core.git.Snapshot
import legit.core.graph.GraphLayout
import legit.core.graph.GraphNode
import legit.core.graph.layOutGraph
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.measureTimedValue

/** Reads the repositories listed in LEGIT_TEST_REPOS, separated by colons. Does nothing without it. */
class RealRepositoryTest {

    @Test
    fun readRealRepositories() = runTest {
        val folders: List<String>
        val results = LinkedHashMap<String, Pair<Snapshot, GraphLayout>>()

        // 1. Setup
        run {
            folders = System.getenv("LEGIT_TEST_REPOS").orEmpty().split(':').filter { it.isNotEmpty() }
        }

        // 2. Test
        run {
            folders.forEach { folder ->
                val repository = assertNotNull(Repository.open(Path.of(folder)), folder)
                val (snapshot, readTime) = measureTimedValue { repository.read() }
                val (graph, graphTime) = measureTimedValue {
                    layOutGraph(
                        snapshot.commits.map {
                            object : GraphNode {
                                override val id = it.hash
                                override val parents = it.parents
                                override val isLoose = it.isStash
                            }
                        },
                    )
                }

                results[folder] = snapshot to graph
                println("${repository.name}: ${snapshot.commits.size} commits, ${snapshot.refs.size} refs, " +
                    "${snapshot.workingTree.fileCount} changed, ${graph.laneCount} lanes, read in $readTime, laid out in $graphTime")
            }
        }

        // 3. Assert
        run {
            results.forEach { (folder, result) ->
                val (snapshot, graph) = result
                val order = snapshot.commits.withIndex().associate { it.value.hash to it.index }

                assertEquals(snapshot.commits.size, order.size, "$folder has a commit twice")
                assertEquals(snapshot.commits.size, graph.rows.size)
                snapshot.commits.forEach { commit ->
                    commit.parents.forEach { parent ->
                        assertTrue((order[parent] ?: Int.MAX_VALUE) > order.getValue(commit.hash), "$folder: ${commit.hash}")
                    }
                }
            }
        }
    }

    /** Compares the lines counted here with Git's own count, for every file in recent commits. */
    @Test
    fun readRealDiffs() = runTest(timeout = 2.minutes) {
        val folders: List<String>
        val differences = ConcurrentLinkedQueue<String>()
        val count = AtomicInteger()

        // 1. Setup
        run {
            folders = System.getenv("LEGIT_TEST_REPOS").orEmpty().split(':').filter { it.isNotEmpty() }
        }

        // 2. Test
        run {
            folders.forEach { folder ->
                val repository = assertNotNull(Repository.open(Path.of(folder)), folder)
                val commits = repository.read().commits.take(COMMITS)
                val turns = Semaphore(6)

                withContext(Dispatchers.Default) {
                    commits.forEach { commit ->
                        launch {
                            turns.withPermit {
                                repository.readChanges(commit).take(FILES).forEach { file ->
                                    val diff = repository.readDiff(file, ChangeSet.Committed(commit))
                                    val counted = if (diff.isBinary) null to null else diff.added to diff.removed

                                    count.incrementAndGet()

                                    if (!diff.isCut && counted != file.added to file.removed) {
                                        differences += "$folder ${commit.shortHash} ${file.path}: $counted, $file"
                                    }
                                }
                            }
                        }
                    }
                }
            }
            println("Compared $count files")
        }

        // 3. Assert
        run {
            assertEquals(emptyList(), differences.take(20))
        }
    }

    private companion object {
        const val COMMITS = 60
        const val FILES = 40
    }
}
