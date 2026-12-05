package co.golink.tester.domain.browse

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer

@Serializable
data class BrowseListResponse(
    val data: List<BrowseEntryEnvelope> = emptyList(),
    val meta: BrowseMeta? = null,
)

@Serializable
data class BrowseEntryEnvelope(
    val data: BrowseEntry,
    // Backup: o servidor já tinha este ficheiro (upload_key) e devolveu-o.
    val deduplicated: Boolean = false,
)

@Serializable
data class BrowseEntry(
    val id: String,
    val type: String,
    val attributes: BrowseAttributes,
    @Serializable(with = BrowseRelationshipsSerializer::class)
    val relationships: BrowseRelationships? = null,
)

/**
 * Sem nenhuma relação (ficheiro na raiz, sem partilha, sem criador/EXIF) o PHP
 * serializa `"relationships": []`. Trata `[]` como objeto vazio.
 */
object BrowseRelationshipsSerializer :
    JsonTransformingSerializer<BrowseRelationships>(BrowseRelationships.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonArray) JsonObject(emptyMap()) else element
}

@Serializable
data class BrowseRelationships(
    val shared: SharedRelationship? = null,
    val members: TeamMembersRelationship? = null,
    // Convites por aceitar da Team Folder (mesma forma: email, cor, permissão + status).
    val invitations: TeamMembersRelationship? = null,
    // Pasta-mãe (id + nome, possivelmente cifrado). Usado pela Atividade recente.
    val parent: ParentRelationship? = null,
    // EXIF (largura × altura das imagens) — cartões dos anexos do calendário.
    val exif: ExifRelationship? = null,
)

@Serializable
data class ExifRelationship(val data: ExifData? = null)

@Serializable
data class ExifData(val attributes: ExifAttributes? = null)

/** Número ou texto conforme o servidor: lido como JsonElement. */
@Serializable
data class ExifAttributes(val width: JsonElement? = null, val height: JsonElement? = null)

@Serializable
data class ParentRelationship(
    val data: ParentRefData? = null,
)

@Serializable
data class ParentRefData(
    val id: String? = null,
    val attributes: ParentRefAttributes? = null,
)

@Serializable
data class ParentRefAttributes(
    val name: String? = null,
    val name_encrypted: String? = null,
)

@Serializable
data class TeamMembersRelationship(
    val data: List<TeamMemberEnvelope> = emptyList(),
)

@Serializable
data class TeamMemberEnvelope(
    val data: TeamMemberEntry,
)

@Serializable
data class TeamMemberEntry(
    val id: String,
    val type: String,
    val attributes: TeamMemberAttributes,
)

@Serializable
data class TeamMemberAttributes(
    val email: String,
    val name: String? = null,
    val avatar: String? = null,
    val color: String? = null,
    val permission: String? = null,
    // Só nos membros: com atividade nos últimos ~2 min.
    val online: Boolean = false,
    // Só nos convites: pending / accepted / rejected.
    val status: String? = null,
)

@Serializable
data class SharedRelationship(
    val data: SharedRefData? = null,
)

@Serializable
data class SharedRefData(
    val id: String? = null,
    val type: String? = null,
    val attributes: SharedRefAttributes? = null,
)

@Serializable
data class SharedRefAttributes(
    val permission: String? = null,
    val protected: Boolean? = null,
    val item_id: String? = null,
    val protectedPasswordShow: Boolean? = null,
    val showpassword_in: String? = null,
    val expire_in: Int? = null,
    val expire_in_minutes: Int? = null,
    val expires_at: String? = null,
    val download_limit: Int? = null,
    val download_count: Int? = null,
    val view_limit: Int? = null,
    val view_count: Int? = null,
    val token: String? = null,
    val link: String? = null,
    val type: String? = null,
    // Expirado ou sem downloads/visualizações: Links públicos lista-os na mesma.
    val active: Boolean? = null,
)

@Serializable
data class BrowseAttributes(
    val name: String,
    // E2E Fase 2: nome cifrado (o cliente decifra). Null → usa `name` em claro.
    val name_encrypted: String? = null,
    val basename: String? = null,
    val mimetype: String? = null,
    val filesize: String? = null,
    val file_url: String? = null,
    val thumbnail: JsonElement? = null,
    val color: String? = null,
    val emoji: JsonElement? = null,
    val isTeamFolder: Boolean = false,
    // Raiz da Team Folder (os filhos herdam isTeamFolder) e dono; null = servidor antigo.
    val is_team_root: Boolean? = null,
    // Ficheiro dentro de uma pasta de equipa (nome em claro); null = servidor antigo/listagem leve.
    val in_team_folder: Boolean? = null,
    val owner_id: String? = null,
    // Pesquisa/Recentes: posso editar (dono, dono da equipa ou membro can-edit); null = não enviado.
    val can_edit: Boolean? = null,
    val items: Int? = null,
    val trashed_items: Int? = null,
    val parent_id: String? = null,
    val created_at: String? = null,
    val updated_at: String? = null,
    // ISO-8601 (UTC) — created_at/updated_at são localizados e não ordenáveis.
    val created_at_iso: String? = null,
    val updated_at_iso: String? = null,
    val deleted_at: String? = null,
    val encrypted: Boolean = false,
    /** Antivírus: null | pending | clean | infected | error | skipped. */
    val scan_status: String? = null,
    /** Editor de documentos: revisão do conteúdo (deteção de conflitos). */
    val content_revision: Int? = null,
    // Tamanho em bytes (o `filesize` vem formatado): barra relativa e somas.
    val filesize_bytes: Long? = null,
    // Data da foto/vídeo (EXIF) — coluna "Gravado"; null → created_at.
    val captured_at_iso: String? = null,
    // Backups do telemóvel: caminho real da pasta ("DCIM/Camera").
    val device_path: String? = null,
)

@Serializable
data class BrowseMeta(
    val paginate: PaginateMeta? = null,
    val root: BrowseEntryEnvelope? = null,
    // Partilhado comigo: a Team Folder raiz com os membros (e permissões).
    val teamFolder: BrowseEntryEnvelope? = null,
    // Chips do cabeçalho: contagens por tipo e bytes da pasta (independentes do filtro).
    val stats: BrowseStats? = null,
)

@Serializable
data class BrowseStats(
    val folders: Int = 0,
    val video: Int = 0,
    val image: Int = 0,
    val audio: Int = 0,
    val file: Int = 0,
    val files: Int = 0,
    val bytes: Long = 0,
)

@Serializable
data class PaginateMeta(
    val total: Int? = null,
    @SerialName("currentPage") val current_page: Int? = null,
    @SerialName("perPage") val per_page: Int? = null,
    @SerialName("lastPage") val last_page: Int? = null,
)

@Serializable
data class NavigationSection(
    val location: String,
    val name: String,
    val folders: List<NavFolder> = emptyList(),
    val isMovable: Boolean = false,
    val isOpen: Boolean = false,
)

@Serializable
data class NavFolder(
    val id: String,
    val parent_id: String? = null,
    val name: String,
    val name_encrypted: String? = null,
    val team_folder: Boolean? = null,
    val folders: List<NavFolder> = emptyList(),
)

/** Filtro por tipo (video|image|file) e ordenação pedidos ao servidor. */
data class BrowseQuery(
    val type: String? = null,
    val sort: String? = null,
    val direction: String? = null,
)

/** Abertura de um ficheiro/pasta para os "Recentes" da pesquisa. */
@Serializable
data class RecentOpenedBody(
    val id: String,
    val type: String,
)
