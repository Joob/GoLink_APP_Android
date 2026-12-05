package co.golink.tester.domain.browse

import androidx.compose.runtime.Immutable
import co.golink.tester.domain.asEmoji
import co.golink.tester.domain.asUrl

@Immutable
data class ShareInfo(
    val token: String,
    val link: String?,
    val protected: Boolean,
    val permission: String?,
    // Em DIAS (o backend guarda horas em expire_in; convertemos na fronteira).
    val expireIn: Int?,
    val downloadLimit: Int? = null,
    val downloadCount: Int? = null,
    // Limite de visualizações: o link morre ao gastar a última.
    val viewLimit: Int? = null,
    val viewCount: Int? = null,
    // Validade escolhida, em minutos (o formulário volta a marcar a opção).
    val expireInMinutes: Int? = null,
    // Quando expira DE FACTO (ISO): gastar a última visualização encurta-a.
    val expiresAt: String? = null,
    // Dica da password (definida na web). A app não a edita, mas tem de a
    // devolver ao gravar — senão cada edição feita aqui apagava-a.
    val passwordTipAllowed: Boolean = false,
    val passwordTip: String? = null,
    // false = expirado/esgotado (o link já não abre); servidor antigo → true.
    val active: Boolean = true,
)

/** Horas (expire_in do backend) → dias, arredondando para cima; null/<=0 → null. */
fun expireHoursToDays(hours: Int?): Int? =
    hours?.takeIf { it > 0 }?.let { (it + 23) / 24 }

@Immutable
data class TeamMember(
    val id: String,
    val email: String,
    val name: String?,
    val avatarUrl: String?,
    val color: String?,
    val permission: String?,
    val online: Boolean = false,
)

// @Immutable: estes modelos nunca são mutados após criação (a lista de membros
// é sempre substituída, nunca alterada). Sem isto o Compose tratava BrowseItem
// como instável por causa do List<TeamMember> e recompunha todas as linhas a
// cada mudança de estado — jank no scroll.
@Immutable
sealed interface BrowseItem {
    val id: String
    val name: String
    val parentId: String?
    val updatedAt: String?
    val createdAt: String?
    // ISO-8601 (UTC) para ordenação; createdAt/updatedAt são strings localizadas.
    val createdAtIso: String?
    val updatedAtIso: String?
    // Só itens no lixo (ISO-8601): a linha do lixo mostra "há X dias" desde que foi para o lixo.
    val deletedAtIso: String?
    val share: ShareInfo?

    // E2E Fase 2: ciphertext do nome (quando cifrado). Guardado para poder
    // decifrar em contextos que não passam pelo BrowseRepository (ex.: favoritas).
    val nameEncrypted: String?

    @Immutable
    data class Folder(
        override val id: String,
        override val name: String,
        override val parentId: String?,
        override val updatedAt: String?,
        override val createdAt: String?,
        override val createdAtIso: String?,
        override val updatedAtIso: String?,
        override val share: ShareInfo?,
        override val deletedAtIso: String? = null,
        val color: String?,
        val emoji: String?,
        val isTeamFolder: Boolean,
        val itemCount: Int?,
        val filesize: String?,
        val members: List<TeamMember> = emptyList(),
        override val nameEncrypted: String? = null,
        /** Convites ainda por aceitar (Team Folder). */
        val pendingInvites: List<TeamMember> = emptyList(),
        val filesizeBytes: Long = 0,
        /** Backups do telemóvel: caminho real ("DCIM/Camera"). */
        val devicePath: String? = null,
        /** Raiz da Team Folder (só ela tem membros: sair/dissolver); null = servidor antigo. */
        val isTeamRoot: Boolean? = null,
        /** Dono da pasta; null = servidor antigo. */
        val ownerId: String? = null,
    ) : BrowseItem

    @Immutable
    data class File(
        override val id: String,
        override val name: String,
        override val parentId: String?,
        override val updatedAt: String?,
        override val createdAt: String?,
        override val createdAtIso: String?,
        override val updatedAtIso: String?,
        override val share: ShareInfo?,
        override val deletedAtIso: String? = null,
        val basename: String,
        val mimetype: String?,
        val type: String,
        val filesize: String?,
        val thumbnailUrl: String?,
        val fileUrl: String?,
        val encrypted: Boolean = false,
        override val nameEncrypted: String? = null,
        val filesizeBytes: Long = 0,
        /** Data da captura (EXIF), ISO; null → createdAtIso. */
        val capturedAtIso: String? = null,
        /** Antivírus (só ficheiros em claro): pending | infected | … */
        val scanStatus: String? = null,
        /** Revisão do conteúdo (editor de documentos envia-a como base_revision). */
        val contentRevision: Int? = null,
        /** Dono do ficheiro; null = servidor antigo. */
        val ownerId: String? = null,
        /** Pesquisa/Recentes: false = só ver (membro can-view); null = não enviado. */
        val canEdit: Boolean? = null,
        /** Dimensões (EXIF) das imagens, quando o servidor as envia. */
        val imageWidth: Int? = null,
        val imageHeight: Int? = null,
        /** Dentro de uma pasta de equipa (nome em claro); null = o servidor não disse. */
        val inTeamFolder: Boolean? = null,
    ) : BrowseItem
}

private fun BrowseRelationships?.toPendingInvites(): List<TeamMember> =
    this?.invitations?.data
        ?.filter { it.data.attributes.status.isNullOrBlank() || it.data.attributes.status == "pending" }
        ?.map { envelope ->
            val entry = envelope.data
            TeamMember(
                id = entry.id,
                email = entry.attributes.email,
                name = null,
                avatarUrl = null,
                color = entry.attributes.color,
                permission = entry.attributes.permission,
            )
        } ?: emptyList()

private fun BrowseRelationships?.toMembers(): List<TeamMember> =
    this?.members?.data?.map { envelope ->
        val entry = envelope.data
        TeamMember(
            id = entry.id,
            email = entry.attributes.email,
            name = entry.attributes.name,
            avatarUrl = entry.attributes.avatar,
            color = entry.attributes.color,
            permission = entry.attributes.permission,
            online = entry.attributes.online,
        )
    }?.distinctBy { it.id } ?: emptyList() // o dono chegou a vir 2× do servidor

private fun BrowseRelationships?.toShareInfo(): ShareInfo? {
    val attrs = this?.shared?.data?.attributes ?: return null
    val token = attrs.token ?: return null
    return ShareInfo(
        token = token,
        link = attrs.link,
        protected = attrs.protected ?: false,
        permission = attrs.permission,
        expireIn = expireHoursToDays(attrs.expire_in),
        downloadLimit = attrs.download_limit,
        downloadCount = attrs.download_count,
        viewLimit = attrs.view_limit,
        viewCount = attrs.view_count,
        expireInMinutes = attrs.expire_in_minutes ?: attrs.expire_in?.takeIf { it > 0 }?.let { it * 60 },
        expiresAt = attrs.expires_at,
        passwordTipAllowed = attrs.protectedPasswordShow ?: false,
        passwordTip = attrs.showpassword_in,
        active = attrs.active ?: true,
    )
}

fun BrowseEntry.toItem(): BrowseItem = if (type == "folder") {
    BrowseItem.Folder(
        id = id,
        name = attributes.name,
        parentId = attributes.parent_id,
        updatedAt = attributes.updated_at,
        createdAt = attributes.created_at,
        createdAtIso = attributes.created_at_iso,
        updatedAtIso = attributes.updated_at_iso,
        share = relationships.toShareInfo(),
        deletedAtIso = attributes.deleted_at,
        color = attributes.color,
        emoji = attributes.emoji.asEmoji(),
        isTeamFolder = attributes.isTeamFolder,
        itemCount = attributes.items,
        filesize = attributes.filesize,
        members = relationships.toMembers(),
        nameEncrypted = attributes.name_encrypted,
        pendingInvites = relationships.toPendingInvites(),
        filesizeBytes = attributes.filesize_bytes ?: 0,
        devicePath = attributes.device_path,
        isTeamRoot = attributes.is_team_root,
        ownerId = attributes.owner_id,
    )
} else {
    BrowseItem.File(
        id = id,
        name = attributes.name,
        parentId = attributes.parent_id,
        updatedAt = attributes.updated_at,
        createdAt = attributes.created_at,
        createdAtIso = attributes.created_at_iso,
        updatedAtIso = attributes.updated_at_iso,
        share = relationships.toShareInfo(),
        deletedAtIso = attributes.deleted_at,
        basename = attributes.basename ?: attributes.name,
        mimetype = attributes.mimetype,
        type = type,
        filesize = attributes.filesize,
        thumbnailUrl = attributes.thumbnail.asUrl(),
        fileUrl = attributes.file_url,
        encrypted = attributes.encrypted,
        nameEncrypted = attributes.name_encrypted,
        filesizeBytes = attributes.filesize_bytes ?: 0,
        capturedAtIso = attributes.captured_at_iso,
        scanStatus = attributes.scan_status,
        contentRevision = attributes.content_revision,
        ownerId = attributes.owner_id,
        canEdit = attributes.can_edit,
        imageWidth = relationships?.exif?.data?.attributes?.width.asIntOrNull(),
        imageHeight = relationships?.exif?.data?.attributes?.height.asIntOrNull(),
        inTeamFolder = attributes.in_team_folder,
    )
}

private fun kotlinx.serialization.json.JsonElement?.asIntOrNull(): Int? =
    (this as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
