package com.mplayer.local.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import com.mplayer.local.ui.theme.MplayerTheme
import kotlin.math.min

/**
 * 播放/下载图形按钮的纯矢量绘制版(fix round 4,方案 A):
 * ⏮ ⏸ ▶ ⏭ ⬇ 这批码点属 Unicode emoji 呈现类(Emoji_Presentation=Yes),
 * 真机(HyperOS/Android 15)上会被系统 emoji 字体劫持渲染成彩色图形 ——
 * ⏸(U+23F8)即使追加 \uFE0E 文本变体选择符仍变橙色圆角方块,字符层面无法修复,
 * 与黑白极简风格冲突。故改用 Compose Canvas 直接画 Path:
 * 无图片/无 vector-xml 资源、零第三方依赖、直角硬边无底色,贴合等宽/线条美学。
 * 颜色统一跟随 [MplayerTheme.colors.ink](当前固定白天模式,见 Theme.kt)。
 * ✓(U+2713,见 [CheckIcon])同属 emoji 呈现类码点,同一理由走矢量。
 *
 * size 传 [Dp.Unspecified](默认)时按调用方 modifier/父约束定尺寸;
 * 各调用点自定大小以对齐原字形视觉:播放页传输键 ~28dp、迷你条 ~22dp、下载/对勾 ~16dp。
 */

/** 共用外壳:容器内按比例绘制;onDraw 以 (w, h) 归一化坐标(画布实际像素)为基准。 */
@Composable
private fun GlyphCanvas(
    color: Color,
    size: Dp,
    modifier: Modifier,
    onDraw: DrawScope.(w: Float, h: Float) -> Unit,
) {
    // size 显式给定则套在调用方 modifier 之外;Unspecified 时交由父约束决定(无约束则不占位)
    val sized = if (size != Dp.Unspecified) modifier.size(size) else modifier
    Canvas(modifier = sized) { onDraw(this.size.width, this.size.height) }
}

/** 播放键:右指实心三角 ▶。 */
@Composable
fun PlayIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val triangle = Path().apply {
            moveTo(w * 0.20f, h * 0.10f)
            lineTo(w * 0.90f, h * 0.50f)
            lineTo(w * 0.20f, h * 0.90f)
            close()
        }
        drawPath(triangle, color)
    }
}

/** 暂停键:两根实心竖条 ⏸。 */
@Composable
fun PauseIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        drawRect(
            color,
            topLeft = Offset(w * 0.14f, h * 0.10f),
            size = Size(w * 0.22f, h * 0.80f),
        )
        drawRect(
            color,
            topLeft = Offset(w * 0.64f, h * 0.10f),
            size = Size(w * 0.22f, h * 0.80f),
        )
    }
}

/** 上一曲键:左竖条 + 两个左指三角(下一曲的镜像,原 ⏮ 字形 emoji 劫持风险)。 */
@Composable
fun PrevIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        drawRect(
            color,
            topLeft = Offset(w * 0.06f, h * 0.14f),
            size = Size(w * 0.10f, h * 0.72f),
        )
        val near = Path().apply {
            moveTo(w * 0.54f, h * 0.14f)
            lineTo(w * 0.22f, h * 0.50f)
            lineTo(w * 0.54f, h * 0.86f)
            close()
        }
        val far = Path().apply {
            moveTo(w * 0.94f, h * 0.14f)
            lineTo(w * 0.62f, h * 0.50f)
            lineTo(w * 0.94f, h * 0.86f)
            close()
        }
        drawPath(near, color)
        drawPath(far, color)
    }
}

/** 下一曲键:两个右指三角 + 右竖条(原 ⏭ 字形 emoji 劫持风险)。 */
@Composable
fun NextIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val near = Path().apply {
            moveTo(w * 0.06f, h * 0.14f)
            lineTo(w * 0.38f, h * 0.50f)
            lineTo(w * 0.06f, h * 0.86f)
            close()
        }
        val far = Path().apply {
            moveTo(w * 0.46f, h * 0.14f)
            lineTo(w * 0.78f, h * 0.50f)
            lineTo(w * 0.46f, h * 0.86f)
            close()
        }
        drawPath(near, color)
        drawPath(far, color)
        drawRect(
            color,
            topLeft = Offset(w * 0.84f, h * 0.14f),
            size = Size(w * 0.10f, h * 0.72f),
        )
    }
}

/** 下载键:向下箭头(竖杆 + V 头),线条描边风格,原 ⬇(U+2B07)emoji 劫持风险。 */
@Composable
fun DownloadIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val stroke = Stroke(
            width = min(w, h) * 0.12f,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Miter,
        )
        // 竖杆
        drawLine(
            color,
            start = Offset(w * 0.50f, h * 0.10f),
            end = Offset(w * 0.50f, h * 0.68f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Butt,
        )
        // V 头(不闭合,描边)
        val head = Path().apply {
            moveTo(w * 0.16f, h * 0.38f)
            lineTo(w * 0.50f, h * 0.80f)
            lineTo(w * 0.84f, h * 0.38f)
        }
        drawPath(head, color, style = stroke)
    }
}

/**
 * 已下载键:两段折线对勾 ✓ 的矢量版(✓ U+2713 属 emoji 呈现类,真机会被系统 emoji 字体
 * 劫持成彩色图形 —— 与 round 4 ⏸ 教训同理,字符层面无法修复,故直接画 Path)。
 * 线条描边风格与 [DownloadIcon] 一致(Butt 端帽、0.12·min 线宽);调用方常配 inkDim 弱化灰
 * 表达「不可再点」。
 */
@Composable
fun CheckIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val stroke = Stroke(
            width = min(w, h) * 0.12f,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Miter,
        )
        // 对勾:两段折线(不闭合,描边)
        val check = Path().apply {
            moveTo(w * 0.18f, h * 0.55f)
            lineTo(w * 0.42f, h * 0.78f)
            lineTo(w * 0.85f, h * 0.22f)
        }
        drawPath(check, color, style = stroke)
    }
}

/** 顺序播放键:右指直线箭头(横杆 + V 头),线条描边风格,播放模式四档之一。 */
@Composable
fun SequenceIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val stroke = Stroke(
            width = min(w, h) * 0.12f,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Miter,
        )
        // 横杆
        drawLine(
            color,
            start = Offset(w * 0.10f, h * 0.50f),
            end = Offset(w * 0.72f, h * 0.50f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Butt,
        )
        // V 头(顶点伸出杆外,指向右)
        val head = Path().apply {
            moveTo(w * 0.48f, h * 0.24f)
            lineTo(w * 0.86f, h * 0.50f)
            lineTo(w * 0.48f, h * 0.76f)
        }
        drawPath(head, color, style = stroke)
    }
}

/** 随机播放键:两条对角交叉线 + 右端双箭头头,线条描边风格,播放模式四档之一。 */
@Composable
fun ShuffleIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val stroke = Stroke(
            width = min(w, h) * 0.12f,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Miter,
        )
        // 两条对角交叉线
        drawLine(color, Offset(w * 0.08f, h * 0.24f), Offset(w * 0.92f, h * 0.76f), stroke.width, StrokeCap.Butt)
        drawLine(color, Offset(w * 0.08f, h * 0.76f), Offset(w * 0.92f, h * 0.24f), stroke.width, StrokeCap.Butt)
        // 右下末端 V 头(指向右下)
        val headDown = Path().apply {
            moveTo(w * 0.72f, h * 0.60f)
            lineTo(w * 0.92f, h * 0.76f)
            lineTo(w * 0.72f, h * 0.92f)
        }
        drawPath(headDown, color, style = stroke)
        // 右上末端 V 头(指向右上)
        val headUp = Path().apply {
            moveTo(w * 0.72f, h * 0.08f)
            lineTo(w * 0.92f, h * 0.24f)
            lineTo(w * 0.72f, h * 0.40f)
        }
        drawPath(headUp, color, style = stroke)
    }
}

/** 单曲循环键:圆弧(留缺口示循环方向)+ 箭头头 + 中央数字 1(实心细竖条),播放模式四档之一。 */
@Composable
fun RepeatOneIcon(
    modifier: Modifier = Modifier,
    color: Color = MplayerTheme.colors.ink,
    size: Dp = Dp.Unspecified,
) {
    GlyphCanvas(color, size, modifier) { w, h ->
        val stroke = Stroke(
            width = min(w, h) * 0.12f,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Miter,
        )
        // 圆弧:12 点起顺时针 300°,缺口在左上
        drawArc(
            color,
            startAngle = -90f,
            sweepAngle = 300f,
            useCenter = false,
            topLeft = Offset(w * 0.14f, h * 0.14f),
            size = Size(w * 0.72f, h * 0.72f),
            style = stroke,
        )
        // 缺口处箭头头(指向右=顺时针行进方向)
        val head = Path().apply {
            moveTo(w * 0.38f, h * 0.06f)
            lineTo(w * 0.52f, h * 0.14f)
            lineTo(w * 0.38f, h * 0.26f)
        }
        drawPath(head, color, style = stroke)
        // 中央数字 1(实心细竖条,直角硬边风格)
        drawRect(color, topLeft = Offset(w * 0.47f, h * 0.34f), size = Size(w * 0.06f, h * 0.30f))
    }
}
