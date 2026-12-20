package cc.baseballmaster.core

import cc.baseballmaster.scoring.live.earnedReviewLimits as sharedReviewLimits
import cc.baseballmaster.scoring.live.earnedReviewPitchers as sharedReviewPitchers
import cc.baseballmaster.scoring.live.needsEarnedRunReview as sharedNeedsReview
import cc.baseballmaster.scoring.live.needsSplitEarnedReview as sharedNeedsSplit

// Preserve the public properties consumed by the existing history and report screens.
val PitchEntry.needsSplitEarnedReview: Boolean get() = sharedNeedsSplit
val PitchEntry.needsEarnedRunReview: Boolean get() = sharedNeedsReview
val PitchEntry.earnedReviewPitchers: Map<String, Int> get() = sharedReviewPitchers
val PitchEntry.earnedReviewLimits: Map<String, Int> get() = sharedReviewLimits
