package com.moodwizard.space

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock
import com.pico.spatial.ml.readback.readbackContent
import com.pico.spatial.ml.securemr.Pipeline
import com.pico.spatial.ml.securemr.SpatialMLInstance
import com.pico.spatial.ml.securemr.SpatialMLSession
import com.pico.spatial.ml.securemr.Tensor
import java.io.IOException
import java.lang.ref.Reference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val EDGE = 512
private const val READY_MS = 7_000L
private const val DEADLINE_MS = 12_000L
private val captureBusy = AtomicBoolean(false)

private fun checkCamera(context: Context) {
    if (
        context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
    ) {
        throw SecurityException("请先允许相机权限，再重新施法")
    }
}

/**
 * One right-eye rectified VST exposure per explicit gesture. Call from a foreground scope,
 * cancelling it on pause. The caller owns the returned bitmap; no file or background stream is
 * created. This is not a screenshot of the rendered stage.
 */
suspend fun captureView(context: Context): Bitmap {
    val app = context.applicationContext
    checkCamera(app)
    // A timeout can race the hand-off. Retain the result here until consumed so an
    // abandoned frame is recycled even if the UI dispatcher never receives it.
    val result = AtomicReference<Bitmap?>(null)
    try {
        withTimeoutOrNull(DEADLINE_MS) {
            suspendCancellableCoroutine<Unit> { reply ->
                if (!captureBusy.compareAndSet(false, true)) {
                    reply.resumeWithException(IOException("上一次取景还在结束，请稍后再试"))
                    return@suspendCancellableCoroutine
                }
                try {
                    // A native Binder read may block past cancellation. Keep the UI
                    // deadline independent and retain the gate until that read exits.
                    val worker =
                        Thread(
                            {
                                try {
                                    fun checkActive() {
                                        if (
                                            !reply.isActive || Thread.currentThread().isInterrupted
                                        ) {
                                            throw InterruptedException("已取消取景")
                                        }
                                    }
                                    val bitmap = readOneExposure(app, ::checkActive)
                                    result.set(bitmap)
                                    if (reply.isActive) reply.resume(Unit)
                                    else result.getAndSet(null)?.recycle()
                                } catch (e: Exception) {
                                    if (reply.isActive)
                                        reply.resumeWithException(
                                            when (e) {
                                                is IOException,
                                                is SecurityException -> e
                                                else -> IOException("无法读取透视画面，请确认已授权并在头显内重试", e)
                                            }
                                        )
                                } catch (e: LinkageError) {
                                    if (reply.isActive)
                                        reply.resumeWithException(
                                            IOException("当前设备缺少兼容的 PICO SpatialML 服务", e)
                                        )
                                } finally {
                                    captureBusy.set(false)
                                }
                            },
                            "MoodWizard-OneShot",
                        )
                    reply.invokeOnCancellation { worker.interrupt() }
                    worker.start()
                } catch (e: Throwable) {
                    captureBusy.set(false)
                    throw e
                }
            }
        } ?: throw IOException("取景超时，请稍后重试")
        checkCamera(app)
        return result.getAndSet(null) ?: throw IOException("未取得可用的透视画面")
    } finally {
        result.getAndSet(null)?.recycle()
    }
}

private fun readOneExposure(app: Context, checkActive: () -> Unit): Bitmap {
    checkActive()
    checkCamera(app)
    val service = SpatialMLInstance.create(app)
    val start = SystemClock.elapsedRealtime()
    while (!service.ready) {
        checkActive()
        if (SystemClock.elapsedRealtime() - start >= READY_MS) {
            throw IOException("PICO 相机服务尚未就绪，请在真机上重试")
        }
        Thread.sleep(50)
    }
    checkActive()
    val session =
        service.createSession(
            SpatialMLSession.InitInfo(EDGE, EDGE, 0, 0, 0, SpatialMLSession.ContainerType.DISABLED)
        ) ?: throw IOException("PICO 相机服务已断开")
    // A fresh output prevents any previous gesture from appearing as this one.
    val rgba =
        session.newGlobalTensor(
            Tensor.MultiDimensionalInitInfo(
                Tensor.DataType.Image.R8G8B8A8_U,
                intArrayOf(EDGE, EDGE),
            )
        )
    val pipeline =
        session.newPipeline().apply {
            val rightRgb =
                newLocalTensor(
                    Tensor.MultiDimensionalInitInfo(
                        Tensor.DataType.Image.R8G8B8_U,
                        intArrayOf(EDGE, EDGE),
                    )
                )
            rectifiedVSTAccess(rightRgb, null, null, null)
            convertColor(Pipeline.ColorConversion.RGB_TO_RGBA, rightRgb, rgba)
        }
    checkActive()
    checkCamera(app)
    val task = pipeline.submit(emptyMap(), null, null)
    try {
        // submit only schedules a run. The readback waits for pending writes.
        // Retry an empty snapshot of that *same* global, never the VST operator.
        repeat(4) { pass ->
            checkActive()
            checkCamera(app)
            if (pass != 0) Thread.sleep(75L)
            checkActive()
            val pixels = IntArray(EDGE * EDGE)
            try {
                var lit = false
                // Synchronous on the isolated worker. use{} always unmaps and
                // closes the snapshot, including cancellation during the copy.
                rgba.readbackContent().use { snapshot ->
                    checkActive()
                    val bytes = snapshot.buffer.duplicate().apply { rewind() }
                    if (bytes.remaining() < pixels.size * 4) throw IOException("透视画面数据不完整")
                    for (i in pixels.indices) {
                        if (i % (EDGE * 16) == 0) checkActive()
                        val red = bytes.get().toInt() and 255
                        val green = bytes.get().toInt() and 255
                        val blue = bytes.get().toInt() and 255
                        bytes.get() // RGBA byte order, opaque alpha for the Android bitmap.
                        if (red or green or blue != 0) lit = true
                        pixels[i] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
                    }
                }
                checkActive()
                if (lit) return Bitmap.createBitmap(pixels, EDGE, EDGE, Bitmap.Config.ARGB_8888)
            } finally {
                pixels.fill(0)
            }
        }
        throw IOException("画面为空，请在光线充足处重新施法")
    } finally {
        // 6.3.4 exposes no public session.close or task.await. Keep all handles
        // strongly reachable through the last read, then release our references.
        Reference.reachabilityFence(task)
        Reference.reachabilityFence(pipeline)
        Reference.reachabilityFence(rgba)
        Reference.reachabilityFence(session)
        Reference.reachabilityFence(service)
    }
}
