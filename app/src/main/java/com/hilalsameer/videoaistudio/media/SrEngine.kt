package com.hilalsameer.videoaistudio.media

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * QuickSRNetSmall super-resolution (0.14.0, TD-040): a small
 * genuine neural network from Qualcomm's AI Hub Models
 * (BSD-3-Clause; the trained weights originate in the AIMET
 * Model Zoo, also BSD-3-Clause — see the bundled
 * QUICKSRNET-LICENSE.txt), run fully on-device through the
 * ONNX Runtime the app already ships. No internet, no
 * classical filter chain wearing an AI label.
 *
 * The network is fixed-shape: one 128x128 RGB tile in
 * [0, 1] (input "image"), one 512x512 tile out (output
 * "upscaled_image") — a x4 upscale. Frames are processed in
 * overlapping tiles whose kept regions partition the output
 * exactly (see [SrPlan.keepRange]); a frame smaller than
 * one tile is edge-padded up to the tile size and the
 * padding is cropped away with the kept range.
 *
 * Verified before integration (TD-040, host): the bundled
 * file's output is bit-identical to the upstream release
 * asset, and on real frames it beats a plain Lanczos x4 by
 * +0.13 to +0.42 dB RGB-PSNR (test pattern, synthetic
 * detail, and a real photograph). The FSRCNN and ESPCN
 * checkpoints tried first measured WORSE than Lanczos and
 * were rejected — the measurements are in TD-040.
 */
class SrEngine(modelFile: File) : Closeable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        modelFile.absolutePath,
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    )

    private fun directBuffer(floats: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** Run one 128x128 tile (CHW floats in [0,1]); returns CHW 512x512 floats. */
    private fun runTile(input: FloatArray): FloatArray {
        val buf = directBuffer(input.size)
        buf.put(input)
        buf.rewind()
        val tensor = OnnxTensor.createTensor(env, buf, TILE_SHAPE)
        try {
            session.run(mapOf(INPUT_NAME to tensor)).use { res ->
                val outBuf = (res.get(OUTPUT_NAME).get() as OnnxTensor).floatBuffer
                val out = FloatArray(3 * OUT_TILE * OUT_TILE)
                outBuf.get(out)
                return out
            }
        } finally {
            tensor.close()
        }
    }

    /**
     * Enhance one frame; the result is exactly SCALE times the
     * source in both dimensions. Pixel work is plain ARGB int
     * arrays — no drawing APIs — so what runs here is what the
     * plan describes.
     */
    fun enhance(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val srcPx = IntArray(w * h)
        src.getPixels(srcPx, 0, w, 0, 0, w, h)
        val outW = w * SrPlan.SCALE
        val outH = h * SrPlan.SCALE
        val outPx = IntArray(outW * outH)
        val xs = SrPlan.tileStarts(w)
        val ys = SrPlan.tileStarts(h)
        val tileIn = FloatArray(3 * SrPlan.TILE * SrPlan.TILE)
        for (yi in ys.indices) {
            for (xi in xs.indices) {
                // Fill the tile input, edge-replicating where the
                // frame is smaller than the tile.
                for (ty in 0 until SrPlan.TILE) {
                    val sy = (ys[yi] + ty).coerceAtMost(h - 1)
                    for (tx in 0 until SrPlan.TILE) {
                        val sx = (xs[xi] + tx).coerceAtMost(w - 1)
                        val px = srcPx[sy * w + sx]
                        val o = ty * SrPlan.TILE + tx
                        tileIn[o] = ((px shr 16) and 0xFF) / 255f
                        tileIn[TILE_AREA + o] = ((px shr 8) and 0xFF) / 255f
                        tileIn[2 * TILE_AREA + o] = (px and 0xFF) / 255f
                    }
                }
                val tileOut = runTile(tileIn)
                val keepX = SrPlan.keepRange(xi, xs, w)
                val keepY = SrPlan.keepRange(yi, ys, h)
                val srcOffX = keepX.first - xs[xi] * SrPlan.SCALE
                val srcOffY = keepY.first - ys[yi] * SrPlan.SCALE
                for (oy in keepY) {
                    val ty = oy - keepY.first + srcOffY
                    for (ox in keepX) {
                        val tx = ox - keepX.first + srcOffX
                        val o = ty * OUT_TILE + tx
                        val r = (tileOut[o] * 255f).toInt().coerceIn(0, 255)
                        val g = (tileOut[OUT_AREA + o] * 255f).toInt().coerceIn(0, 255)
                        val b = (tileOut[2 * OUT_AREA + o] * 255f).toInt().coerceIn(0, 255)
                        outPx[oy * outW + ox] =
                            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
        }
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, outW, 0, 0, outW, outH)
        return out
    }

    override fun close() {
        session.close()
    }

    companion object {
        private const val INPUT_NAME = "image"
        private const val OUTPUT_NAME = "upscaled_image"
        private const val OUT_TILE = SrPlan.TILE * SrPlan.SCALE
        private const val TILE_AREA = SrPlan.TILE * SrPlan.TILE
        private const val OUT_AREA = OUT_TILE * OUT_TILE
        private val TILE_SHAPE = longArrayOf(1, 3, SrPlan.TILE.toLong(), SrPlan.TILE.toLong())

        const val MODEL_ASSET = "quicksrnet_small_x4.onnx.b64"
        const val MODEL_FILE = "quicksrnet_small_x4.onnx"

        /**
         * Decode the bundled model to filesDir on first use (the
         * house asset pattern: gtcrn.onnx.b64, the burn fonts).
         * A size mismatch re-decodes, so a model swap in an
         * update can never leave a stale file behind.
         */
        fun ensureModelFile(context: Context): File {
            val f = File(context.filesDir, MODEL_FILE)
            val bytes = context.assets.open(MODEL_ASSET).bufferedReader().use { it.readText() }
            val decoded = Base64.decode(bytes, Base64.DEFAULT)
            if (!f.exists() || f.length() != decoded.size.toLong()) {
                f.writeBytes(decoded)
            }
            return f
        }
    }
}
