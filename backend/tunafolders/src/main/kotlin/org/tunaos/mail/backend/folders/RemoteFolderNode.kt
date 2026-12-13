package org.tunaos.mail.backend.folders

import com.fsck.k9.mail.FolderType

/**
 * Provider-neutral description of a remote folder or label in a flat folder list.
 *
 * @property id The folder's server id.
 * @property parentId The parent folder's server id, or `null` when top-level.
 * @property label The single-segment display name (not a full path).
 * @property type The local [FolderType] to mirror into [com.fsck.k9.backend.api.BackendStorage].
 * @property changeable Whether the user may rename or delete this folder (system folders set `false`).
 * @property canHoldChildren Whether new folders can be created under this node (e.g. Proton labels set `false`).
 */
data class RemoteFolderNode(
    val id: String,
    val parentId: String?,
    val label: String,
    val type: FolderType,
    val changeable: Boolean,
    val canHoldChildren: Boolean,
)
