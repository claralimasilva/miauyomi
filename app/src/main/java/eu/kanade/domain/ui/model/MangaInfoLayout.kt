package eu.kanade.domain.ui.model

import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.kmk.KMR

// KMK -->
enum class MangaInfoLayout(val titleRes: StringResource) {
    DEFAULT(KMR.strings.manga_info_layout_default),
    HERO(KMR.strings.manga_info_layout_hero),
}
// KMK <--
