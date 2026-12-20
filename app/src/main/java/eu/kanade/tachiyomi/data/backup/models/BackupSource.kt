package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class BackupSource(
    @ProtoNumber(1) var name: String = "",
    @ProtoNumber(2) var sourceId: Long,
    @ProtoNumber(3) val lang: String = "",
    @ProtoNumber(4) val extensionName: String? = null,
    @ProtoNumber(5) val extensionPackage: String? = null,
)
