package cc.baseballmaster.scorekeeper

import androidx.compose.runtime.Composable

internal const val useReducedCorners = false

/** The normal app does not link the experimental statistics library. */
@Composable
internal fun StatisticsTab(model: ScorekeeperViewModel) = StatisticsScreen(model)
