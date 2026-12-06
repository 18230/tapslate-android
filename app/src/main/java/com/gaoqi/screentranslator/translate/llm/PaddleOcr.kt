package com.gaoqi.screentranslator.translate.llm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.gaoqi.screentranslator.App
import com.gaoqi.screentranslator.translate.CancelToken
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On-device PaddleOCR (PP-OCRv6 small detection + recognition, Apache-2.0) through ONNX Runtime.
 * Chinese, Japanese, English and the Latin-script languages are read by the main recogniser; lines it cannot
 * read (Korean, Cyrillic, Thai, Arabic, Devanagari) are read again by that script's PP-OCRv5 recogniser.
 * Models live in assets/ocr; nothing leaves the phone.
 */
object PaddleOcr {
    class Line(val text: String, val box: Rect, val score: Float, val script: String)

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = LinkedHashMap<String, OrtSession>(4, 0.75f, true)
    private val dicts = HashMap<String, Array<String>>()
    val SCRIPTS = listOf("korean", "eslav", "th", "arabic", "devanagari")
    private const val MAX_SCRIPT_SESSIONS = 1
    var lastTiming = ""
    /** Test-only overrides from files/ocr_cfg (key=value lines); absent in normal use. */
    private val cfgMap: Map<String, String> by lazy {
        runCatching { java.io.File(App.ctx.filesDir, "ocr_cfg").readLines().mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap() }.getOrDefault(emptyMap())
    }
    private fun cfg(k: String) = cfgMap[k]
    private val mainName get() = cfg("rec") ?: "main"
    @Volatile private var trialLog = ""
    @Volatile private var lastScript: String? = null

    fun available(): Boolean = runCatching { App.ctx.assets.open("ocr/det.onnx").close(); true }.getOrDefault(false)

    @Synchronized private fun session(name: String): OrtSession = sessions.getOrPut(name) {
        val bytes = App.ctx.assets.open("ocr/$name.onnx").use { it.readBytes() }
        OrtSession.SessionOptions().use { opts ->
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            opts.setIntraOpNumThreads(if (name == "det") 4 else cfg("threads")?.toIntOrNull() ?: 2) // XNNPACK crashed in ORT 1.20 on this model (SIGSEGV)
            env.createSession(bytes, opts)
        }
    }

    /** Keeps det + main loaded and evicts older script recognisers so background RAM stays small. */
    @Synchronized private fun trimScriptSessions(keep: String?) {
        val core = setOf("det", "rec_$mainName")
        val extras = sessions.keys.filter { it !in core && it != keep?.let { s -> "rec_$s" } }
        val drop = (extras.size - (if (keep == null) MAX_SCRIPT_SESSIONS else MAX_SCRIPT_SESSIONS - 1)).coerceAtLeast(0)
        for (i in 0 until drop) {
            val k = extras[i]
            sessions.remove(k)?.let { runCatching { it.close() } }
        }
    }

    @Synchronized private fun dict(name: String): Array<String> = dicts.getOrPut(name) {
        val chars = App.ctx.assets.open("ocr/${name.removeSuffix("q")}.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }.split("\n")
        (listOf("") + chars + listOf(" ")).toTypedArray()
    }

    /** Loads only the detector and main recogniser; extra scripts load lazily when actually seen on screen. */
    fun warm() {
        runCatching { session("det"); session("rec_$mainName"); dict("rec_$mainName") }
        lastScript?.let { s -> runCatching { session("rec_$s"); dict("rec_$s") } }
    }
    private val workers by lazy { cfg("workers")?.toIntOrNull() ?: 4 }
    private val batchN by lazy { cfg("batch")?.toIntOrNull() ?: 4 }
    private val pool by lazy { java.util.concurrent.Executors.newFixedThreadPool(workers) }

    fun recognize(bmp: Bitmap, cancel: CancelToken): List<Line> {
        val t0 = SystemClock.elapsedRealtime()
        val boxes = detect(bmp)
        cancel.throwIfCancelled()
        val t1 = SystemClock.elapsedRealtime()
        var picked = "-"; var reread = 0; var tSample = 0L; var early = false; var tProbe = 0L; var tAll = 0L
        val long = boxes.indices.filter { boxes[it].width() >= boxes[it].height() * 3 }
        // A few sample lines are read first. When most of them are another script, the script model reads the
        // page first and the main model only re-reads what it could not, instead of every line being read twice.
        val byW0 = long.sortedBy { boxes[it].width() }
        val probe = if (byW0.size >= 6) listOf(byW0.last(), byW0[byW0.size - 2], byW0[byW0.size / 2], byW0[byW0.size / 2 - 1]).distinct() else emptyList()
        val out = arrayOfNulls<Line>(boxes.size)
        if (probe.isNotEmpty()) {
            // Only the start of each sample line is read: a few words tell the script, and wide crops are slow.
            val clipped = boxes.mapIndexed { i, b -> if (i in probe) clip(b) else b }
            val pr = rec(bmp, probe.map { clipped[it] }, mainName)
            val pq = probe.indices.map { k -> quality(pr[k].first, pr[k].second, clipped[probe[k]]) }
            tProbe = SystemClock.elapsedRealtime() - t1
            val badK = probe.indices.filter { k -> looksBad(Line(pr[k].first, clipped[probe[k]], pr[k].second, "main")) || pq[k] < 0.6 }
            if (badK.size >= 2) {
                cancel.throwIfCancelled()
                val best = pickScript(bmp, clipped, badK.map { probe[it] }, badK.map { pq[it] }.average(), cancel)
                tSample = SystemClock.elapsedRealtime()
                if (best != null) {
                    early = true; picked = best
                    val rest = boxes.indices.toList()
                    val sr = rec(bmp, rest.map { boxes[it] }, best)
                    val weak = ArrayList<Int>()
                    rest.forEachIndexed { k, i ->
                        val qs = quality(sr[k].first, sr[k].second, boxes[i])
                        val prev = out[i]
                        if (prev != null && quality(prev.text, prev.score, boxes[i]) > qs) return@forEachIndexed
                        out[i] = Line(sr[k].first, boxes[i], sr[k].second, best)
                        // Icon-sized boxes are left to the script reading: the main model only turns icons into stray CJK.
                        if (prev == null && qs < 0.9 && (sr[k].first.isBlank() || (boxes[i].width() >= boxes[i].height() * 1.6 && sr[k].first.any { it.isLetter() }))) weak.add(i)
                    }
                    reread = weak.size; tAll = SystemClock.elapsedRealtime() - t1
                    cancel.throwIfCancelled()
                    val mr = rec(bmp, weak.map { boxes[it] }, mainName)
                    weak.forEachIndexed { k, i ->
                        val qm = quality(mr[k].first, mr[k].second, boxes[i]); val cur = out[i]!!
                        if (qm > quality(cur.text, cur.score, boxes[i]) + 0.03) out[i] = Line(mr[k].first, boxes[i], mr[k].second, "main")
                    }
                }
            }
        }
        if (!early) {
            val todo = boxes.indices.filter { out[it] == null }
            val main = rec(bmp, todo.map { boxes[it] }, mainName)
            todo.forEachIndexed { k, i -> out[i] = Line(main[k].first, boxes[i], main[k].second, "main") }
        }
        val t2 = SystemClock.elapsedRealtime()
        val res = out.map { it!! }.toMutableList()
        if (!early) {
            // Lines the main model could not read come back blank, as stray symbols, or with a low score.
            val bad = res.indices.filter { looksBad(res[it]) }
            val badLong = long.filter { it in bad }
            if (badLong.size >= 3 && badLong.size >= long.size * 0.1f) {
                cancel.throwIfCancelled()
                val byW = badLong.sortedBy { boxes[it].width() }
                val sample = listOf(byW[byW.size / 2], byW.last()).distinct()
                val best = pickScript(bmp, boxes, sample, sample.map { quality(res[it].text, res[it].score, boxes[it]) }.average(), cancel)
                tSample = SystemClock.elapsedRealtime()
                if (best != null) {
                    picked = best
                    // Every letter line is re-read, not only the broken ones: the main model reads Thai or
                    // Devanagari as plausible Latin ("salnswn"), which no symbol check catches.
                    val cand = res.indices.filter { i ->
                        i in bad || shortFor(res[i].text, boxes[i]) ||
                            (res[i].text.any { it.isLetter() } && quality(res[i].text, res[i].score, boxes[i]) < 0.95)
                    }
                    reread = cand.size
                    val r = rec(bmp, cand.map { boxes[it] }, best)
                    cand.forEachIndexed { k, i ->
                        val qs = quality(r[k].first, r[k].second, boxes[i]); val qm = quality(res[i].text, res[i].score, boxes[i])
                        if (qs > qm + (if (i in bad) 0.0 else 0.03)) res[i] = Line(r[k].first, boxes[i], r[k].second, best)
                    }
                }
            }
        }
        val t3 = SystemClock.elapsedRealtime()
        trimScriptSessions(if (picked == "-") lastScript else picked)
        lastTiming = "det=${t1 - t0}ms rec=${t2 - t1}ms script[$picked${if (early) ",early" else ""}]=${t3 - t2}ms(pick ${if (tSample > 0) tSample - t1 else 0}) probe=$tProbe all=$tAll trials=$trialLog reread=$reread boxes=${boxes.size}"
        return res
    }

    private fun clip(b: Rect): Rect = Rect(b.left, b.top, minOf(b.right, b.left + b.height() * 10), b.bottom)

    private fun nativeChar(model: String, c: Char): Boolean = when (model) {
        "korean" -> c in '\uAC00'..'\uD7AF' || c in '\u1100'..'\u11FF' || c in '\u3130'..'\u318F'
        "eslav" -> c in '\u0400'..'\u04FF'
        "th" -> c in '\u0E00'..'\u0E7F'
        "arabic" -> c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' || c in '\u08A0'..'\u08FF'
        "devanagari" -> c in '\u0900'..'\u097F'
        else -> c.isLetter()
    }

    /** Tries script models on sample lines (lastScript first) and stops early only on a genuine native-script match. */
    private fun pickScript(bmp: Bitmap, boxes: List<Rect>, sample: List<Int>, mainScore: Double, cancel: CancelToken): String? {
        var best: String? = null; var bestScore = mainScore + 0.1
        trialLog = "n${sample.size} "
        val tryOrder = (listOfNotNull(lastScript) + SCRIPTS).distinct()
        val sampleBoxes = sample.map { boxes[it] }
        for (s in tryOrder) {
            cancel.throwIfCancelled()
            val tt = SystemClock.elapsedRealtime()
            val r = rec(bmp, sampleBoxes, s)
            val rawQ = r.indices.map { quality(r[it].first, r[it].second, sampleBoxes[it]) }.average()
            val totalChars = r.sumOf { p -> p.first.count { !it.isWhitespace() } }.coerceAtLeast(1)
            val nativeChars = r.sumOf { p -> p.first.count { nativeChar(s, it) } }
            val nativeRatio = nativeChars.toDouble() / totalChars
            // Discount models that hallucinate ASCII look-alikes (e.g. korean reading Cyrillic as Latin).
            val q = if (nativeRatio < 0.15) rawQ * 0.55 else rawQ
            trialLog += "$s:${SystemClock.elapsedRealtime() - tt} "
            if (q > bestScore) {
                best = s; bestScore = q
                if (nativeRatio >= 0.35 && q >= 0.82 && q > mainScore + 0.25) break
            }
        }
        if (best != null) lastScript = best
        return best
    }

    private fun looksBad(l: Line): Boolean {
        val t = l.text.trim()
        if (t.isEmpty()) return l.box.width() > l.box.height() * 2
        val letters = t.count { it.isLetterOrDigit() }
        return l.score < 0.6f || letters < t.length * 0.5f || (l.text.count { it == ' ' } > t.length / 3 && t.length > 4)
    }

    /** A reading of digits and symbols far too short for its box ("，450" on a full headline): the rest was another script. */
    private fun shortFor(text: String, box: Rect): Boolean {
        val chars = text.count { !it.isWhitespace() }
        return chars < box.width().toDouble() / box.height().coerceAtLeast(1) * 0.6
    }

    /** How well a reading looks: its score, discounted for blanks and stray symbols. */
    private fun quality(text: String, score: Float, box: Rect): Double {
        val t = text.trim(); if (t.isEmpty()) return 0.0
        // Vowel signs and tone marks (Devanagari, Thai) count as real text, not as stray symbols.
        fun real(c: Char) = c.isLetterOrDigit() || Character.getType(c).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() }
        val chars = t.count { !it.isWhitespace() }
        val good = t.count { real(it) }.toDouble() / chars.coerceAtLeast(1)
        // A reading far too short for its box (three symbols on a full-width line) is a wrong script.
        val expect = box.width().toDouble() / box.height().coerceAtLeast(1) * 0.6
        val cover = (chars / expect.coerceAtLeast(1.0)).coerceAtMost(1.0)
        return score * good * cover
    }


    // ---- detection (DB) ----

    private fun detect(bmp: Bitmap): List<Rect> {
        val W = bmp.width; val H = bmp.height
        val s = min(1f, 1280f / max(W, H))
        val w = max(32, (W * s / 32f).roundToInt() * 32); val h = max(32, (H * s / 32f).roundToInt() * 32)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bmp) small.recycle()
        val plane = w * h
        val buf = FloatBuffer.allocate(3 * plane)
        val arr = buf.array()
        for (i in 0 until plane) {
            val p = px[i]
            arr[i] = (((p and 0xFF) / 255f) - 0.485f) / 0.229f                    // B
            arr[plane + i] = ((((p shr 8) and 0xFF) / 255f) - 0.456f) / 0.224f     // G
            arr[2 * plane + i] = ((((p shr 16) and 0xFF) / 255f) - 0.406f) / 0.225f // R
        }
        val prob: FloatArray
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, h.toLong(), w.toLong())).use { x ->
            session("det").run(mapOf("x" to x)).use { r ->
                val t = r[0] as OnnxTensor
                val fb = t.floatBuffer; prob = FloatArray(fb.remaining()); fb.get(prob)
            }
        }
        // Connected regions above the threshold, each kept as its axis-aligned box grown back by the unclip distance.
        val label = IntArray(plane)
        val stack = IntArray(plane)
        val out = ArrayList<Rect>()
        var id = 0
        for (start in 0 until plane) {
            if (label[start] != 0 || prob[start] <= 0.2f) continue
            id++
            var sp = 0; stack[sp++] = start; label[start] = id
            var x0 = w; var x1 = -1; var y0 = h; var y1 = -1; var area = 0; var sum = 0.0
            while (sp > 0) {
                val p = stack[--sp]; val x = p % w; val y = p / w
                area++; sum += prob[p]
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                if (x > 0) { val q = p - 1; if (label[q] == 0 && prob[q] > 0.2f) { label[q] = id; stack[sp++] = q } }
                if (x < w - 1) { val q = p + 1; if (label[q] == 0 && prob[q] > 0.2f) { label[q] = id; stack[sp++] = q } }
                if (y > 0) { val q = p - w; if (label[q] == 0 && prob[q] > 0.2f) { label[q] = id; stack[sp++] = q } }
                if (y < h - 1) { val q = p + w; if (label[q] == 0 && prob[q] > 0.2f) { label[q] = id; stack[sp++] = q } }
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (min(bw, bh) < 3) continue
            if (sum / area < 0.45) continue
            val d = area * 1.4f / (2f * (bw + bh))
            val sx = W.toFloat() / w; val sy = H.toFloat() / h
            val r = Rect(((x0 - d) * sx).toInt().coerceAtLeast(0), ((y0 - d) * sy).toInt().coerceAtLeast(0),
                ((x1 + 1 + d) * sx).toInt().coerceAtMost(W), ((y1 + 1 + d) * sy).toInt().coerceAtMost(H))
            if (r.width() > 1 && r.height() > 1) out += r
        }
        out.sortWith(compareBy({ it.top / 10 }, { it.left }))
        return out
    }

    // ---- recognition (CTC) ----

    private fun rec(bmp: Bitmap, boxes: List<Rect>, model: String): List<Pair<String, Float>> {
        if (boxes.isEmpty()) return emptyList()
        val name = "rec_$model"
        val sess = session(name); val chars = dict(name)
        val crops = boxes.map { b ->
            val cw = b.width().coerceAtLeast(1); val ch = b.height().coerceAtLeast(1)
            val nw = ceil(48.0 * cw / ch).toInt().coerceIn(1, 3200)
            val c = Bitmap.createBitmap(bmp, b.left, b.top, cw, ch)
            val s = Bitmap.createScaledBitmap(c, nw, 48, true)
            if (c !== s && c !== bmp) c.recycle()
            s
        }
        val order = crops.indices.sortedBy { crops[it].width }
        val res = arrayOfNulls<Pair<String, Float>>(crops.size)
        // Batches of similar width run side by side on a small pool; each session.run uses a couple of threads.
        // A handful of lines is spread over every worker instead of filling one batch.
        val batches = order.chunked(minOf(batchN, (crops.size + workers - 1) / workers).coerceAtLeast(1))
        val futures = batches.map { idx -> pool.submit {
            val mw = idx.maxOf { crops[it].width }
            val plane = 48 * mw
            val buf = FloatBuffer.allocate(idx.size * 3 * plane); val arr = buf.array()
            idx.forEachIndexed { j, i ->
                val c = crops[i]; val cw = c.width
                val px = IntArray(cw * 48); c.getPixels(px, 0, cw, 0, 0, cw, 48)
                val base = j * 3 * plane
                for (y in 0 until 48) for (x in 0 until cw) {
                    val p = px[y * cw + x]; val o = y * mw + x
                    arr[base + o] = (p and 0xFF) / 127.5f - 1f
                    arr[base + plane + o] = ((p shr 8) and 0xFF) / 127.5f - 1f
                    arr[base + 2 * plane + o] = ((p shr 16) and 0xFF) / 127.5f - 1f
                }
            }
            OnnxTensor.createTensor(env, buf, longArrayOf(idx.size.toLong(), 3, 48, mw.toLong())).use { x ->
                sess.run(mapOf("x" to x)).use { r ->
                    val t = r[0] as OnnxTensor
                    val shape = t.info.shape; val T = shape[1].toInt(); val C = shape[2].toInt()
                    val fb0 = t.floatBuffer; val fb = FloatArray(fb0.remaining()); fb0.get(fb)
                    idx.forEachIndexed { j, i ->
                        val sb = StringBuilder(); var sc = 0.0; var n = 0; var prev = -1
                        for (tt in 0 until T) {
                            val off = (j * T + tt) * C
                            var bi = 0; var bv = -1f
                            for (c in 0 until C) { val v = fb[off + c]; if (v > bv) { bv = v; bi = c } }
                            if (bi != 0 && bi != prev && bi < chars.size) { sb.append(chars[bi]); sc += bv; n++ }
                            prev = bi
                        }
                        res[i] = sb.toString() to (if (n > 0) (sc / n).toFloat() else 0f)
                    }
                }
            }
        } }
        futures.forEach { it.get() }
        crops.forEach { it.recycle() }
        return res.map { it ?: ("" to 0f) }
    }
}
