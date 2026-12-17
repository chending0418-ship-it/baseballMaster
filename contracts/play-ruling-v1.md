# 同球补充判定 v1（iOS 3.2.0 / Android 0.9.0）

沿用现有命令、跑者决定、followUps、runnerPitch、scoredBeforeThirdOut。HistoryOperation、ScoringEventRecord 及对应 Android 命令和事件增加可选对象 playRuling。所有字段可省略。无补充判定时省略整个对象。旧档保持原行为。守位 1…9 按棒球编号，可重复经过同一守位，原垒 0 是打者，1…3 是投球前跑者，4 为得分。不得丢弃未知判定继续入库。回放不一致时保留原件并阻止写入。

## 投球及跑垒

- pitchCase（字符串）按命令使用以下值。
- pitch(.ball) 四坏可选 fourthBallWP、fourthBallPB。pitchAdvances（整数数组）按原垒、最终垒成对记录强迫以外的推进。仅有强迫推进沿用普通四坏。记一球、一个打席、BB WP 或 BB PB。
- droppedThirdStrike 可选 thirdStrikeWP、thirdStrikePB、thirdStrikeOut、thirdStrikeThrowError、thirdStrikeCatchError、thirdStrikeAutomatic。以打者实际去向判断上垒或出局。
- runner 可选 looseBallOut 对应 tagOut，defensiveIndifference 对应 relayAdvance，rundownBack 对应 pickoff，rundownForward 对应 caughtStealing，rundownEscape 对应 stolenBase，rundownError 对应 defensiveErrorAdvance。
- pitchRoute（整数数组）依次记录防守守位，末位触杀或接球。pitchOrigin（整数）记录原跑者垒位。pitchErrorPosition（整数）记录责任守位。

## 击球及判罚

- play 使用 battingCall（字符串）。fieldersChoice 对应 doublePlayWide 或 doublePlayDrop，doublePlay 对应 groundDoublePlay，sacrificeFly 或 sacrificeBunt 对应 sacrificeError。error 或 single、double、triple 可用 awardAtPitch、awardAtThrow、awardAllAdvanced。捕手妨碍采用原击球结果，选择 interferencePlay 或 interferenceAward。
- battingRoute（整数数组）为守位传接顺序，如 [6,4,3]，出界时记录传球人。battingError（整数）为责任守位。battingAtThrow（整数数组）按原垒 0…3 记录出手时已到垒位，-1 无人、0 打者未到一垒、4 已得分。命令 decisions 保存原击球去向，事件保存判垒后去向。
- thirdOut（字符串）为 force、beforeFirst、tag、appealForce、appealMiss、appealEarly。appealOrigin（整数）为 0…3，appealBase（整数）为 1…4。
- walkOffBases（整数）普通再见安打按原击球值和制胜跑者推进裁剪为 1…3，合法出墙本垒打用 4。

## 自责分

新记分的 HistoryOperation / Android 对应命令写入 earnedRunVersion（整数）1。旧操作缺失时保持旧判定。按投手及半局重建，保留手工判定和自动跑者口径。投手登场前错失的出局机会不算到新投手，继承跑者归原投手。排除失误、捕逸，保留暴投和四坏强迫推进。提前得分者若无失误仍会在后续确定得分，补计原投手自责分。同一跑者之后实际出局抵消其虚拟出局。三振捕逸或传接失误安全、双杀漏接、牺牲失误补虚拟出局。妨碍上垒本人非自责，不增加虚拟出局。不确定时标为待核。

## 跨端回放与接续

- 新球在 Swift 的 HistoryOperation、Kotlin 的 command 和对应 entry 上保留 earnedRunVersion。更正时沿用原操作版本，未知版本阻止回放。earnedRunHalf 是由本端日志重建的半局缓存，对端写入后可移除。手工复核和更正历史必须保留。
- 双盗传杀保留 caughtDuringDoubleSteal。第三出局前得分按每个跑者的 scoredBeforeThirdOut 区分，false 与缺失不能混用。Pro 击球中有跑者带独立去向时，保留同球其他跑者的普通安打决定。接续比较可接受可重建且逐项一致的自动进垒和默认同名，不能放宽对实际改判的核对。
- 再见安打的原始击球、判垒前的命令和按规则入账的事件分别核对。接受捕手妨碍时保留原击球，按判罚上垒。第三出局使得分无效时不得提示再见。正常记分、改判、重放和跨端回传均按相同口径核算。
