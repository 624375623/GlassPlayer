package com.glassplayer.danmaku

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.sp
import kotlin.math.max

/**
 * 自绘弹幕层。没有引第三方弹幕库（DanmakuFlameMaster 是 View 体系，和 Compose 播放页不好融合），
 * 直接用 Canvas 绘制：
 *
 * - 三种模式：滚动、顶部固定、底部固定；
 * - 轨道贪心分配，同屏不互相压字；轨道全满时直接丢弃后来的弹幕（显示区越小、
 *   轨道越少，被丢的越多，弹幕密度随显示面积自动下降），不再硬塞进同一行叠字；
 * - 时间轴跟播放器 position 走，暂停即冻结；轮询锚点之间按实际播放倍速外推，
 *   倍速播放不再因为锚点重置而一卡一卡；
 * - 每帧只做绘制阶段的重绘（frame 状态只在 draw 里读），不触发重组，保证不掉帧。
 */
private class OverlayCache {
    var items: List<Danmaku>? = null
    var width = -1f
    var height = -1f
    var textSize = -1f
    var laneOf = IntArray(0)
    var widthOf = FloatArray(0)
    var laneHeight = 0f
    var laneCount = 0
    var fixedLanes = 0
    var scrollDuration = 0f
    var density = -1f
}

private const val FIXED_DURATION_MS = 4_000L
private const val SCROLL_DURATION_MS = 8_000f
private const val SCROLL_TAIL_PX = 48f

/** 顶部 / 底部固定弹幕各自最多占几行，多出来的直接丢弃，避免整屏被压住。 */
private const val MAX_FIXED_LANES = 3

/** 轨道分配失败（全满被丢弃）的哨兵值，绘制阶段遇到直接跳过。 */
private const val LANE_DROPPED = Int.MIN_VALUE

@Composable
fun DanmakuOverlay(
    items: List<Danmaku>,
    positionMs: Long,
    playing: Boolean,
    opacity: Float,
    fontColor: Int,
    textScale: Float,
    speedFactor: Float,
    areaFraction: Float,
    playbackSpeed: Float = 1f,
    density: Float = 1f,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    val cache = remember { OverlayCache() }
    val clockMs = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val anchorPos = remember { mutableLongStateOf(positionMs) }
    val anchorClock = remember { mutableLongStateOf(clockMs.longValue) }

    LaunchedEffect(positionMs, playbackSpeed) {
        // 锚点校准：positionMs 每 180ms 轮询一次。外推值按实际倍速折算，正常播放时
        // 投影 ≈ 新轮询值（±轮询延迟的十几毫秒）；取 max 消除轮询延迟造成的回跳，
        // 差距超过容差（快进快退 / A-B 跳转 / 换集）则直接采纳新位置。
        val clockNow = clockMs.longValue
        val projected = anchorPos.longValue +
            ((clockNow - anchorClock.longValue) * playbackSpeed.coerceIn(0.25f, 5f)).toLong()
        val newPos = positionMs
        val tolerance = (250f * playbackSpeed.coerceIn(0.25f, 5f)).toLong()
        anchorPos.longValue = if (playing && newPos - projected in -tolerance..tolerance) {
            maxOf(newPos, projected)
        } else {
            newPos
        }
        anchorClock.longValue = clockNow
    }

    LaunchedEffect(playing) {
        // 暂停时必须退出循环：之前 while(true) + if(playing) 会继续每帧唤醒，
        // 暂停后仍然 60fps 空转，持续耗电
        while (playing) {
            withFrameNanos {
                clockMs.longValue = SystemClock.elapsedRealtime()
            }
        }
    }

    Canvas(modifier) {
        val textSizePx = 14.sp.toPx() * textScale
        paint.textSize = textSizePx
        val alphaInt = (opacity.coerceIn(0.1f, 1f) * 255).toInt()

        val laneHeight = textSizePx * 1.55f
        val areaHeight = size.height * areaFraction.coerceIn(0.1f, 1f)
        val laneCount = max(1, (areaHeight / laneHeight).toInt())
        val fixedLanes = minOf(MAX_FIXED_LANES, laneCount)
        val scrollDuration = SCROLL_DURATION_MS / speedFactor.coerceIn(0.5f, 2f)
        val densityCoerced = density.coerceIn(0.2f, 1f)

        if (cache.items !== items ||
            cache.width != size.width ||
            cache.height != size.height ||
            cache.textSize != textSizePx ||
            cache.laneCount != laneCount ||
            cache.scrollDuration != scrollDuration ||
            cache.density != densityCoerced
        ) {
            cache.items = items
            cache.width = size.width
            cache.height = size.height
            cache.textSize = textSizePx
            cache.laneHeight = laneHeight
            cache.laneCount = laneCount
            cache.fixedLanes = fixedLanes
            cache.scrollDuration = scrollDuration
            cache.density = densityCoerced
            // 只在真正要画的时候量文字宽度：一集上万条弹幕时，全量 measureText 会造成首帧卡顿
            cache.widthOf = FloatArray(items.size) { -1f }
            cache.laneOf = IntArray(items.size)

            fun pickLane(free: FloatArray, start: Float): Int {
                for (lane in free.indices) {
                    if (free[lane] <= start) return lane
                }
                // 所有轨道都占着：丢弃这条，不往已占用的行里硬塞（塞进去就会叠字）
                return -1
            }

            val keepThreshold = (densityCoerced * 1000f).toInt()
            // 三种模式各用各的轨道池：滚动占满整个显示区，顶部/底部分别只有 3 行
            val scrollFree = FloatArray(laneCount) { -1e18f }
            val topFree = FloatArray(fixedLanes) { -1e18f }
            val bottomFree = FloatArray(fixedLanes) { -1e18f }
            for (i in items.indices) {
                val item = items[i]
                // 密度抽样：按索引做确定性散列，同一集重复绘制结果稳定、不闪
                if (keepThreshold < 1000) {
                    val bucket = (((i * 2654435761L) and 0x7FFFFFFFL) % 1000L).toInt()
                    if (bucket >= keepThreshold) {
                        cache.laneOf[i] = LANE_DROPPED
                        continue
                    }
                }
                val start = item.timeMs.toFloat()
                when (item.mode) {
                    DanmakuMode.SCROLL -> {
                        val lane = pickLane(scrollFree, start)
                        if (lane < 0) {
                            cache.laneOf[i] = LANE_DROPPED
                        } else {
                            cache.laneOf[i] = lane
                            // 轨道何时能放下一条：只要上一条的「尾巴」已经完全进入屏幕
                            // 就够了，不必等它走完整个行程。以前占满 scrollDuration
                            // 全程，一条轨道 8 秒才放一条，同屏永远只有几条。
                            val estWidth = item.text.length * textSizePx * 0.62f + SCROLL_TAIL_PX
                            val occupy = scrollDuration * (estWidth / (size.width + estWidth))
                            scrollFree[lane] = start + occupy.coerceIn(
                                scrollDuration * 0.10f,
                                scrollDuration,
                            )
                        }
                    }

                    DanmakuMode.TOP -> {
                        val lane = pickLane(topFree, start)
                        if (lane < 0) {
                            cache.laneOf[i] = LANE_DROPPED
                        } else {
                            cache.laneOf[i] = -(lane + 1)
                            topFree[lane] = start + FIXED_DURATION_MS.toFloat()
                        }
                    }

                    DanmakuMode.BOTTOM -> {
                        val lane = pickLane(bottomFree, start)
                        if (lane < 0) {
                            cache.laneOf[i] = LANE_DROPPED
                        } else {
                            cache.laneOf[i] = -(lane + 1) - 100
                            bottomFree[lane] = start + FIXED_DURATION_MS.toFloat()
                        }
                    }
                }
            }
        }

        val sinceAnchor =
            ((clockMs.longValue - anchorClock.longValue) * playbackSpeed.coerceIn(0.25f, 5f))
                .toLong()
                // 轮询间隔 180ms，倍速下折算最多 ~1s；超过说明播放器已停止吐进度（异常），
                // 冻结等下一个锚点。以前固定钳 400ms：倍速时外推跟不上真实进度，
                // 每次锚点重置都瞬移一下，看起来一卡一卡。
                .coerceIn(0L, 1_500L)
        val now = anchorPos.longValue + if (playing) sinceAnchor else 0L

        var index = lowerBound(items, now - scrollDuration.toLong() - FIXED_DURATION_MS)
        // 颜色 / 阴影每条都一样，循环外设一次；原来每画一条都走一遍 setShadowLayer。
        // 阴影透明度必须跟着整体不透明度走：阴影固定全黑时，文字调透明只会显得
        // 「变暗」而不是真的透出去（半透明字 + 80% 黑阴影 = 灰字）。
        paint.color = (alphaInt shl 24) or (fontColor and 0xFFFFFF)
        paint.setShadowLayer(3f, 0f, 1.5f, ((alphaInt * 0.8f).toInt() shl 24) or 0x000000)
        while (index < items.size) {
            val item = items[index]
            if (item.timeMs > now) break
            val encodedLane = cache.laneOf.getOrElse(index) { 0 }
            if (encodedLane == LANE_DROPPED) {
                index++
                continue
            }
            var width = cache.widthOf.getOrElse(index) { -1f }
            if (width < 0f) {
                width = paint.measureText(item.text)
                if (index < cache.widthOf.size) cache.widthOf[index] = width
            }
            when (item.mode) {
                DanmakuMode.SCROLL -> {
                    val lane = encodedLane.coerceAtLeast(0)
                    val elapsed = (now - item.timeMs).toFloat()
                    if (elapsed in 0f..scrollDuration) {
                        val progress = elapsed / scrollDuration
                        val x = size.width - progress * (size.width + width + SCROLL_TAIL_PX)
                        val baseline = (lane * laneHeight) + textSizePx + 4f
                        paint.textAlign = android.graphics.Paint.Align.LEFT
                        drawIntoCanvas {
                            it.nativeCanvas.drawText(item.text, x, baseline, paint)
                        }
                    }
                }

                DanmakuMode.TOP -> {
                    if (now - item.timeMs <= FIXED_DURATION_MS) {
                        val lane = (-encodedLane - 1).coerceIn(0, max(0, cache.fixedLanes - 1))
                        val baseline = (lane * laneHeight) + textSizePx + 4f
                        paint.textAlign = android.graphics.Paint.Align.CENTER
                        drawIntoCanvas {
                            it.nativeCanvas.drawText(item.text, size.width / 2f, baseline, paint)
                        }
                    }
                }

                DanmakuMode.BOTTOM -> {
                    if (now - item.timeMs <= FIXED_DURATION_MS) {
                        val lane = (-encodedLane - 101).coerceIn(0, max(0, cache.fixedLanes - 1))
                        val baseline = size.height - 108f - (lane * laneHeight)
                        paint.textAlign = android.graphics.Paint.Align.CENTER
                        drawIntoCanvas {
                            it.nativeCanvas.drawText(item.text, size.width / 2f, baseline, paint)
                        }
                    }
                }
            }
            index++
        }
    }
}

private fun lowerBound(items: List<Danmaku>, timeMs: Long): Int {
    var lo = 0
    var hi = items.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (items[mid].timeMs < timeMs) lo = mid + 1 else hi = mid
    }
    return lo
}
