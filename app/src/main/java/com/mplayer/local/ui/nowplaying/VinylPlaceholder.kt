package com.mplayer.local.ui.nowplaying

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlin.math.min

/**
 * 无歌词态补位:线稿黑胶唱盘(纯 Canvas,ink 线条于纸底,零位图)+ 盘下「暂无歌词」注脚。
 *
 * **动效三原则(艺术评审拍板)**:
 * 1. **转动锚(非对称必须)**:径向对称的圆盘做匀速旋转是**不可见**的 —— 唱纹/标签圈全是
 *    圆,转不转看起来一样。盘面在 0.78 外纹半径处放**一枚墨点**(唱针起点,12 点方向)作
 *    为唯一非对称元素:它是整个画面里唯一会因旋转改变位置的东西,也是转速可感知的唯一理由。
 * 2. **马达惯性**:启动匀加速(0 → ω_max,300ms)、停止匀减速(ω → 0,300ms)后帧循环
 *    **退出**(零空转帧)—— 线性速度斜坡 = 平滑的马达起转/滑行,不是生硬的启停。
 * 3. **物理正确转速**:ω_max = 360°/18s(20°/s)= 真实 33⅓ RPM。低速下盘面依旧可感,
 *    靠的正是转动锚(PIN 1 的墨点)—— 对称部分转不转都一样,锚点在低速下仍清晰 betray 转动。
 *
 * **实现**:帧循环逐帧积分角度(`withFrameNanos`,dt 取帧间纳秒差,首帧/零 dt 跳过积分、
 * 大 dt 截断防后台回前台跳帧),不用 `rememberInfiniteTransition` —— 它不能暂停/冻结,
 * 停止后仍逐帧烧 GPU。**角度永不重置**:暂停/续播、切歌都保留当前相位(唱片没换盘,
 * 不该跳回 12 点)。
 *
 * 视觉层级(墨色由重到轻):外圈剪影(ink 2dp)> 标签圈(ink 1.5dp)> 唱纹(inkDim 1dp)
 * + 中心孔/锚点(ink 实心);描边圆头,与 GlyphIcons 线条惯例一致。
 */
@Composable
fun VinylPlaceholder(isPlaying: Boolean, modifier: Modifier = Modifier) {
    val c = MplayerTheme.colors
    var angle by remember { mutableFloatStateOf(0f) }
    var velocity by remember { mutableFloatStateOf(0f) }

    // 马达状态机:播放或尚在滑行(velocity > 0)期间逐帧积分;两者皆否 → 退出,零空转帧
    LaunchedEffect(isPlaying) {
        var lastNanos = 0L
        while (isPlaying || velocity > 0f) {
            withFrameNanos { frameNanos ->
                if (lastNanos == 0L) {
                    // 首帧只有基线没有 dt,跳过积分防角度跳变
                    lastNanos = frameNanos
                    return@withFrameNanos
                }
                val dt = ((frameNanos - lastNanos) / 1_000_000_000.0).toFloat()
                lastNanos = frameNanos
                if (dt > 0f) {
                    // 速度向目标线性逼近(±accel·dt 截断):accel = ω_max / 0.3s → 恰 300ms 到位
                    val target = if (isPlaying) MAX_ANGULAR_VELOCITY_DPS else 0f
                    val step = MOTOR_ACCELERATION_DPS2 * min(dt, MAX_DT_SECONDS)
                    velocity = when {
                        velocity < target -> (velocity + step).coerceAtMost(target)
                        velocity > target -> (velocity - step).coerceAtLeast(target)
                        else -> velocity
                    }
                    angle = (angle + velocity * dt) % 360f
                }
            }
        }
    }

    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(modifier = Modifier.size(DISC_DIAMETER_DP)) {
                val radius = size.minDimension / 2f
                val center = Offset(radius, radius)
                // 全盘旋转(绕中心):唱纹对称,旋转在它们上不可见;锚点是唯一暴露者
                rotate(degrees = angle) {
                    // 外圈:剪影,最重
                    drawCircle(
                        color = c.ink,
                        radius = radius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                    // 唱纹:纹理,最轻(0.78 / 0.60 / 0.42 外纹半径)
                    listOf(0.78f, 0.60f, 0.42f).forEach { fraction ->
                        drawCircle(
                            color = c.inkDim,
                            radius = radius * fraction,
                            center = center,
                            style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    // 标签圈:主体,中等
                    drawCircle(
                        color = c.ink,
                        radius = radius * 0.30f,
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                    )
                    // 中心孔:实心轴点
                    drawCircle(color = c.ink, radius = CENTER_HOLE_RADIUS_DP.toPx(), center = center)
                    // 转动锚(PIN 1):唯一非对称元素 —— 起于 12 点方向的外纹上一枚墨点,
                    // 圆盘匀速旋转全靠它才看得出在转(KDoc 顶部有完整理由)
                    drawCircle(
                        color = c.ink,
                        radius = MARKER_RADIUS_DP.toPx(),
                        center = center + Offset(0f, -radius * 0.78f),
                    )
                }
            }
            Spacer(Modifier.height(CAPTION_GAP_DP))
            // 注脚不随盘转(文本旋转会糊且无必要)
            Text(text = "暂无歌词", style = MplayerType.sectionTab, color = c.inkDim)
        }
    }
}

private const val MAX_ANGULAR_VELOCITY_DPS = 360f / 18f // PIN 3:18s/圈 = 真 33⅓ RPM(用户实测回调)

/** 加速度 = ω_max / 300ms:启动/滑行恰 300ms 到达目标速度(PIN 2 线性斜坡)。 */
private const val MOTOR_ACCELERATION_DPS2 = MAX_ANGULAR_VELOCITY_DPS / 0.3f

/** 单帧 dt 截断:后台回前台等场景帧间隔异常大时,防角度/速度一次跳变。 */
private const val MAX_DT_SECONDS = 0.05f

private val DISC_DIAMETER_DP = 210.dp
private val CENTER_HOLE_RADIUS_DP = 5.dp
private val MARKER_RADIUS_DP = 4.dp
private val CAPTION_GAP_DP = 16.dp
