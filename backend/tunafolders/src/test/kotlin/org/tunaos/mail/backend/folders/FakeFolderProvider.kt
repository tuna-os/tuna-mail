package org.tunaos.mail.backend.folders

import net.thunderbird.core.common.exception.MessagingException

/** An account whose provider describes its folders as [RemoteFolderNode]s already. */
internal class FakeFolderProvider(var folders: List<RemoteFolderNode>) : RemoteFolderProvider<RemoteFolderNode> {
    /** What the next changes fail with, if anything. */
    var failure: MessagingException? = null

    /** Runs after the provider has read its folders, before the caller gets them. */
    var onListed: suspend () -> Unit = {}
    val mirrored = mutableListOf<List<RemoteFolderNode>>()
    val failedChanges = mutableListOf<Pair<String, MessagingException>>()

    override val name = "Fake"

    override suspend fun list(): List<RemoteFolderNode> = folders.also { onListed() }

    override suspend fun create(name: String, parentId: String?) {
        failure?.let { throw it }
        folders = folders + folder(id = "created", label = name, parentId = parentId)
    }

    override suspend fun rename(id: String, name: String) {
        failure?.let { throw it }
        folders = folders.map { if (it.id == id) it.copy(label = name) else it }
    }

    override suspend fun delete(id: String) {
        failure?.let { throw it }
        val gone = mutableSetOf(id)
        do {
            val before = gone.size
            gone += folders.filter { it.parentId in gone }.map { it.id }
        } while (gone.size > before)
        folders = folders.filter { it.id !in gone }
    }

    override fun toNode(folder: RemoteFolderNode) = folder

    override fun onMirrored(folders: List<RemoteFolderNode>) {
        mirrored += folders
    }

    override fun onChangeFailed(what: String, cause: MessagingException) {
        failedChanges += what to cause
    }
}
