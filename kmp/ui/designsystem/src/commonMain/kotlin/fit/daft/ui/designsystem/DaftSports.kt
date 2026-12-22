package fit.daft.ui.designsystem

import androidx.compose.runtime.staticCompositionLocalOf
import fit.daft.domain.model.SportsChoice

/** The rider's sports, provided by the app shell: screens leave out what belongs to the other sport. */
val LocalSportsChoice = staticCompositionLocalOf { SportsChoice.BOTH }

/** Saves a new choice (Settings > Appearance > Sports). */
val LocalSportsChoiceChange = staticCompositionLocalOf<(SportsChoice) -> Unit> { {} }

val SportsChoice.labelKey: String get() = "settings.sports.$id"
