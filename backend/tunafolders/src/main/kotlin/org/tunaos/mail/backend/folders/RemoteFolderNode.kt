package org.tunaos.mail.backend.folders

import com.fsck.k9.mail.FolderType

/**
 * One folder of a provider's tree, with what [RemoteFolderTree] needs to know about it.
 *
 * @property parentId The id of the folder this one is in, or null at the top.
 * @property label The folder's own name, without its parents.
 * @property isChangeable Whether the user may rename or delete it; false for a system folder.
 * @property canHoldChildren Whether a folder can be created in it.
 */
data class RemoteFolderNode(
    val id: String,
    val parentId: String?,
    val label: String,
    val type: FolderType,
    val isChangeable: Boolean,
    val canHoldChildren: Boolean,
)
