package cc.baseballmaster.scorekeeper

import androidx.compose.runtime.Composable

internal const val useReducedCorners = false

/** Keep the original screen, controls and theme for the normal app. */
@Composable
internal fun StatisticsTab(model: ScorekeeperViewModel) = StatisticsScreen(model)
