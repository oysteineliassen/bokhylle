package no.oystein.bokhylle.core

/**
 * Hvite marger rundt omslagsbildet. Bilder fra nettbokhandler er ofte brede (1200 × 630) med omslaget i midten, og da
 * blir omslaget lite på lesebrettet.
 */
object CoverTrim {
    /** Nesten ingen piksler i en marg er noe annet enn hvite (litt støy fra bildekomprimeringen tåles). */
    private const val NOISE = 0.005f
    private const val WHITE = 240

    /** Utsnittet uten marger: [venstre, topp, høyre, bunn] i piksler (høyre/bunn eksklusive). */
    fun bounds(px: IntArray, width: Int, height: Int): IntArray {
        val full = intArrayOf(0, 0, width, height)
        fun ink(x: Int, y: Int) = px[y * width + x].let { minOf((it shr 16) and 0xFF, (it shr 8) and 0xFF, it and 0xFF) < WHITE }
        fun row(y: Int, l: Int, r: Int) = (l until r).count { ink(it, y) } / (r - l).toFloat()
        fun col(x: Int, t: Int, b: Int) = (t until b).count { ink(x, it) } / (b - t).toFloat()

        val top = (0 until height).firstOrNull { row(it, 0, width) > NOISE } ?: return full
        val bottom = (height - 1 downTo top).first { row(it, 0, width) > NOISE } + 1
        val left = (0 until width).firstOrNull { col(it, top, bottom) > NOISE } ?: return full
        val right = (width - 1 downTo left).first { col(it, top, bottom) > NOISE } + 1

        val w = right - left
        val h = bottom - top
        // Det som er igjen, må kunne være et bokomslag, ikke bare en tittel eller en logo på hvit bunn.
        if (w < width / 5 || h < height / 5 || w > h * 2.5f || h > w * 2.5f) return full
        // Et bredt bilde er aldri selve omslaget. Har bildet allerede fasong som et omslag, kan det hvite være omslagets
        // egen bakgrunn: da fjernes bare marger som slutter i en rett kant.
        if (width > height * 0.9f) return intArrayOf(left, top, right, bottom)
        fun edge(at: Int, step: Int, share: (Int) -> Float) = (0 until 4).any { share(at + it * step) > 0.5f }
        return intArrayOf(
            if (edge(left, 1) { col(it, top, bottom) }) left else 0,
            if (edge(top, 1) { row(it, left, right) }) top else 0,
            if (edge(right - 1, -1) { col(it, top, bottom) }) right else width,
            if (edge(bottom - 1, -1) { row(it, left, right) }) bottom else height,
        )
    }
}
