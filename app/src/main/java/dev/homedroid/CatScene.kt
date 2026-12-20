package dev.homedroid

/**
 * The cat as data: shapes, colours (by key) and animation groups, in a 210 x 210 box. Pure Kotlin so
 * it can be tested; [CatArt] draws it on a Canvas. Shapes are ported from the design's SVG, so the
 * path strings are SVG path data (see [SvgPathCore]).
 */
object CatScene {
    const val SIZE = 210f

    sealed interface Shape
    data class PathShape(val d: String) : Shape
    data class Oval(val cx: Float, val cy: Float, val rx: Float, val ry: Float) : Shape
    data class Rect(val x: Float, val y: Float, val w: Float, val h: Float, val r: Float) : Shape

    enum class Anim { NONE, BREATH, BLINK, TAIL }

    sealed interface Node
    /** A filled and/or stroked [shape]; colours are palette keys (see [KEYS]). */
    data class Draw(
        val shape: Shape, val fill: String? = null, val stroke: String? = null, val width: Float = 0f,
        val alpha: Float = 1f, val roundJoin: Boolean = false,
    ) : Node
    /** [children] drawn inside the union of [clip]. */
    data class Clip(val clip: List<Shape>, val children: List<Node>) : Node
    /** [children] animated by [anim] about ([px], [py]). */
    data class Group(val anim: Anim, val px: Float, val py: Float, val children: List<Node>) : Node
    /** The n-th sleeping "Z". */
    data class Zed(val n: Int, val x: Float, val y: Float, val size: Float) : Node

    /** Colour keys a scene may use; [shadow] is always black. */
    val KEYS = setOf("w", "l", "o", "b", "s", "p", "k", "e", "h", "a", "a2", "t", "z", "wh", "y", "d", "shadow")

    private val BASE = mapOf(
        "p" to 0xFFF4A6BA, "k" to 0xFF3A2C34, "e" to 0xFF231B28, "h" to 0xFFFFFFFF, "a" to 0xFFE8647C, "a2" to 0xFFB94A62,
        "t" to 0xFFE5566D, "z" to 0xFF9DB4C8, "wh" to 0xFF4A3F44, "y" to 0xFFF6A1B1, "d" to 0xFF7CC8FF,
    ).mapValues { it.value.toInt() }

    /** Every colour key mapped to ARGB for [coat] under [look]. */
    fun palette(coat: PetCore.Coat, look: PetCore.Look): Map<String, Int> {
        val raw = HashMap<String, Int>(BASE)
        raw["w"] = coat.w; raw["o"] = coat.o; raw["b"] = coat.b; raw["s"] = coat.s; raw["l"] = coat.l
        val out = HashMap<String, Int>()
        for ((k, v) in raw) out[k] = PetCore.mapColor(v, look)
        if (look.night) { out["z"] = 0xFFB01A16.toInt(); out["wh"] = 0xFF600A08.toInt() }
        out["shadow"] = 0xFF000000.toInt()
        return out
    }

    private fun path(d: String) = PathShape(d)
    private fun oval(cx: Float, cy: Float, rx: Float, ry: Float = rx) = Oval(cx, cy, rx, ry)
    private fun fill(s: Shape, key: String, alpha: Float = 1f) = Draw(s, fill = key, alpha = alpha)
    private fun line(d: String, key: String, w: Float, alpha: Float = 1f) = Draw(path(d), stroke = key, width = w, alpha = alpha)

    private val SIT_BODY = path("M100 96C58 96 44 134 46 158C48 180 72 190 100 190C128 190 152 180 154 158C156 134 142 96 100 96Z")
    private val SIT_HEAD = oval(100f, 88f, 56f, 46f)
    private val SIT_EAR_L = path("M52 78C46 52 48 34 58 30C72 34 88 46 94 56Z")
    private val SIT_EAR_R = path("M148 78C154 52 152 34 142 30C128 34 112 46 106 56Z")
    private val SIT_SILHOUETTE = listOf(SIT_BODY, SIT_HEAD, SIT_EAR_L, SIT_EAR_R)

    private val LIE_BODY = path("M60 160C60 140 84 128 116 124C152 118 182 134 182 158C182 180 158 188 116 188C84 188 60 180 60 160Z")
    private val LIE_HEAD = oval(66f, 128f, 46f, 38f)
    private val LIE_EAR_L = path("M26 112C22 84 26 68 36 64C50 68 62 78 66 98Z")
    private val LIE_EAR_R = path("M106 112C110 84 106 68 96 64C82 68 70 78 66 98Z")
    private val LIE_SILHOUETTE = listOf(LIE_BODY, LIE_HEAD, LIE_EAR_L, LIE_EAR_R)

    private val SLEEP_BODY = path("M28 160C30 138 60 128 96 122C136 114 172 126 172 156C172 180 148 192 100 192C56 192 26 184 28 160Z")
    private val SLEEP_HEAD = oval(66f, 152f, 40f, 32f)
    private val SLEEP_EAR_L = path("M42 134C38 116 42 108 48 106C58 110 66 118 68 126Z")
    private val SLEEP_EAR_R = path("M90 130C92 114 90 106 84 104C74 106 68 112 66 122Z")
    private val SLEEP_SILHOUETTE = listOf(SLEEP_BODY, SLEEP_HEAD, SLEEP_EAR_L, SLEEP_EAR_R)

    private fun silhouette(shapes: List<Shape>) = shapes.map { fill(it, "w") }

    private fun sit(pose: PetCore.Pose): List<Node> {
        val play = pose == PetCore.Pose.PLAY
        val hungry = pose == PetCore.Pose.HUNGRY
        val worried = pose == PetCore.Pose.WORRIED
        val body = ArrayList<Node>()
        body += Group(Anim.TAIL, 124f, 180f, listOf(line("M124 180C176 188 196 146 176 126", "o", 13f)))
        body += silhouette(SIT_SILHOUETTE)
        body += fill(path("M60 60C58 48 60 42 64 40C70 42 78 48 82 54Z"), "p", .85f)
        body += fill(path("M140 60C142 48 140 42 136 40C130 42 122 48 118 54Z"), "p", .85f)
        body += Clip(SIT_SILHOUETTE, listOf(
            fill(oval(64f, 56f, 38f, 34f), "o"), fill(oval(142f, 56f, 30f, 34f), "b"),
            fill(oval(58f, 164f, 24f, 34f), "o"), fill(oval(150f, 170f, 26f, 28f), "b"),
            fill(oval(100f, 198f, 80f, 18f), "s", .7f)))
        body += fill(Rect(79f, 145f, 22f, 42f, 11f), "s", .8f)
        body += fill(Rect(77f, 144f, 22f, 42f, 11f), "l")
        if (!play) {
            body += fill(Rect(103f, 145f, 22f, 42f, 11f), "s", .8f)
            body += fill(Rect(101f, 144f, 22f, 42f, 11f), "l")
        }
        body += line(if (play) "M83 176v7M93 176v7" else "M83 176v7M93 176v7M107 176v7M117 176v7", "wh", 1.6f, .5f)
        if (play) {
            body += line("M116 140L134 156", "l", 20f)
            body += fill(oval(137f, 159f, 12f, 10f), "l")
        }
        if (hungry) {
            body += Group(Anim.BLINK, 100f, 90f, listOf(
                fill(oval(80f, 90f, 8.5f, 11f), "e"), fill(oval(120f, 90f, 8.5f, 11f), "e"),
                fill(oval(83f, 85f, 3.6f), "h"), fill(oval(123f, 85f, 3.6f), "h"),
                fill(oval(77f, 96f, 2f), "h"), fill(oval(117f, 96f, 2f), "h")))
        } else if (play) {
            body += line("M72 92Q80 82 88 92M112 92Q120 82 128 92", "k", 3f)
        } else {
            body += Group(Anim.BLINK, 100f, 90f, listOf(
                fill(oval(80f, 90f, 7.5f, 9.5f), "e"), fill(oval(120f, 90f, 7.5f, 9.5f), "e"),
                fill(oval(82.5f, 86f, 3f), "h"), fill(oval(122.5f, 86f, 3f), "h"),
                fill(oval(77.5f, 95f, 1.5f), "h"), fill(oval(117.5f, 95f, 1.5f), "h")))
        }
        body += fill(path("M95 100Q100 98 105 100Q103 106 100 107Q97 106 95 100Z"), "p")
        if (pose == PetCore.Pose.SIT) body += line("M100 107Q97 113 91 111M100 107Q103 113 109 111", "k", 2f)
        if (play) body += Draw(path("M93 108Q100 122 107 108Z"), fill = "t", stroke = "k", width = 1.6f, roundJoin = true)
        if (hungry) {
            body += Draw(oval(100f, 113f, 5f, 6.5f), fill = "t", stroke = "k", width = 1.6f)
            body += line("M68 80L90 71M132 80L110 71", "k", 2.2f)
        }
        if (worried) {
            body += line("M92 112Q96 108 100 112Q104 108 108 112M66 74Q76 66 90 74M134 74Q124 66 110 74", "k", 2.2f)
            body += fill(path("M150 66C146 74 144 78 150 82C156 78 154 74 150 66Z"), "d")
        }
        body += fill(oval(64f, 103f, 9f, 5.5f), "p", .5f)
        body += fill(oval(136f, 103f, 9f, 5.5f), "p", .5f)
        body += line("M56 96L36 91M55 103L35 104M57 109L40 116M144 96L164 91M145 103L165 104M143 109L160 116", "wh", 1.5f)
        if (hungry) {
            body += fill(path("M150 184H198Q196 202 174 202Q152 202 150 184Z"), "a")
            body += fill(oval(174f, 184f, 24f, 5f), "a2")
        }
        val out = ArrayList<Node>()
        out += fill(oval(100f, 195f, 64f, 6f), "shadow", .28f)
        out += Group(Anim.BREATH, 100f, 190f, body)
        if (play) {
            out += line("M162 176C152 168 148 172 142 164", "a", 2f)
            out += fill(oval(178f, 178f, 17f), "a")
            out += line("M166 170q12 6 24 0M164 180q14 8 28 0M170 190q8 4 16 0", "y", 2f)
        }
        return out
    }

    private fun lie(): List<Node> {
        val body = ArrayList<Node>()
        body += Group(Anim.TAIL, 156f, 174f, listOf(line("M156 174C198 176 202 150 190 140", "o", 12f)))
        body += silhouette(LIE_SILHOUETTE)
        body += fill(path("M32 100C30 88 32 80 36 78C42 80 50 86 54 92Z"), "p", .85f)
        body += fill(path("M100 100C102 88 100 80 96 78C90 80 82 86 78 92Z"), "p", .85f)
        body += Clip(LIE_SILHOUETTE, listOf(
            fill(oval(126f, 140f, 40f, 20f), "o"), fill(oval(38f, 102f, 30f, 26f), "o"),
            fill(oval(170f, 160f, 20f, 28f), "b"), fill(oval(100f, 102f, 24f, 26f), "b"),
            fill(oval(110f, 192f, 80f, 14f), "s", .7f)))
        body += line("M130 128C154 132 170 152 160 182", "wh", 1.8f, .3f)
        for (px in listOf(52f, 82f)) {
            body += fill(oval(px + 1.5f, 171f, 14f, 9f), "s", .8f)
            body += fill(oval(px, 170f, 14f, 9f), "l")
            body += line("M${px - 3} 167v5", "wh", 1.4f, .5f)
            body += line("M${px + 3} 167v5", "wh", 1.4f, .5f)
        }
        body += Group(Anim.BLINK, 66f, 128f, listOf(
            fill(oval(50f, 128f, 6.5f, 8.5f), "e"), fill(oval(82f, 128f, 6.5f, 8.5f), "e"),
            fill(oval(52f, 124.5f, 2.5f), "h"), fill(oval(84f, 124.5f, 2.5f), "h"),
            fill(oval(47.5f, 132f, 1.2f), "h"), fill(oval(79.5f, 132f, 1.2f), "h")))
        body += fill(path("M62 139Q66 137 70 139Q68 144 66 145Q64 144 62 139Z"), "p")
        body += line("M66 145Q63 150 58 148M66 145Q69 150 74 148", "k", 1.8f)
        body += fill(oval(38f, 142f, 8f, 4.5f), "p", .5f)
        body += fill(oval(94f, 142f, 8f, 4.5f), "p", .5f)
        body += line("M34 134L16 130M33 140L14 142M36 146L20 152M98 134L108 131M99 140L109 142M96 146L106 150", "wh", 1.5f)
        return listOf(fill(oval(108f, 192f, 80f, 6f), "shadow", .28f), Group(Anim.BREATH, 108f, 188f, body))
    }

    private fun sleep(): List<Node> {
        val body = ArrayList<Node>()
        body += silhouette(SLEEP_SILHOUETTE)
        body += fill(path("M48 124C46 116 48 112 50 112C54 114 58 118 60 122Z"), "p", .85f)
        body += fill(path("M84 122C86 114 84 110 82 110C78 112 74 116 72 120Z"), "p", .85f)
        body += Clip(SLEEP_SILHOUETTE, listOf(
            fill(oval(122f, 132f, 40f, 22f), "o"), fill(oval(162f, 158f, 20f, 30f), "b"),
            fill(oval(46f, 120f, 14f, 11f), "o"), fill(oval(85f, 112f, 10f, 8f), "b"),
            fill(oval(100f, 192f, 76f, 14f), "s", .7f)))
        body += line("M120 130C148 134 166 156 156 188", "wh", 1.8f, .3f)
        for (px in listOf(46f, 74f)) {
            body += fill(oval(px + 1.5f, 179f, 13f, 8f), "s", .8f)
            body += fill(oval(px, 178f, 13f, 8f), "l")
            body += line("M${px - 3} 175v5", "wh", 1.4f, .5f)
            body += line("M${px + 3} 175v5", "wh", 1.4f, .5f)
        }
        body += line("M47 152Q54 159 61 152M71 152Q78 159 85 152", "k", 2.4f)
        body += fill(path("M62 158Q66 156 70 158Q68 163 66 164Q64 163 62 158Z"), "p")
        body += fill(oval(44f, 164f, 8f, 4.5f), "p", .5f)
        body += fill(oval(88f, 164f, 8f, 4.5f), "p", .5f)
        body += line("M30 180C70 202 130 202 168 172", "o", 13f)
        return listOf(fill(oval(100f, 192f, 76f, 6f), "shadow", .28f), Group(Anim.BREATH, 100f, 190f, body),
            Zed(0, 132f, 86f, 18f), Zed(1, 152f, 62f, 26f), Zed(2, 178f, 34f, 34f))
    }

    private val cache = HashMap<PetCore.Pose, List<Node>>()

    /** The drawing for [pose]. Built once per pose. */
    fun of(pose: PetCore.Pose): List<Node> = synchronized(cache) {
        cache.getOrPut(pose) {
            when (pose) {
                PetCore.Pose.LIE -> lie()
                PetCore.Pose.SLEEP -> sleep()
                else -> sit(pose)
            }
        }
    }

    /** Every shape in a scene, nested ones included (for tests and caches). */
    fun shapes(nodes: List<Node>): List<Shape> = nodes.flatMap {
        when (it) {
            is Draw -> listOf(it.shape)
            is Clip -> it.clip + shapes(it.children)
            is Group -> shapes(it.children)
            is Zed -> emptyList()
        }
    }

    fun draws(nodes: List<Node>): List<Draw> = nodes.flatMap {
        when (it) {
            is Draw -> listOf(it)
            is Clip -> draws(it.children)
            is Group -> draws(it.children)
            is Zed -> emptyList()
        }
    }
}
