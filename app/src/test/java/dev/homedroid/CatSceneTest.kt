package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatSceneTest {
    @Test fun everyPoseHasAScene() {
        for (p in PetCore.Pose.entries) assertTrue(p.id, CatScene.of(p).isNotEmpty())
    }

    @Test fun everyPathParsesAndStaysInsideTheBox() {
        for (p in PetCore.Pose.entries) for (s in CatScene.shapes(CatScene.of(p))) {
            if (s !is CatScene.PathShape) continue
            val segs = SvgPathCore.parse(s.d)
            assertTrue("${p.id}: ${s.d}", segs.isNotEmpty() && segs[0].op == 'M')
            for (seg in segs) for (v in seg.v) assertTrue("${p.id}: $v in ${s.d}", v in -1f..CatScene.SIZE + 1f)
        }
    }

    @Test fun everyColourKeyIsInThePalette() {
        for (coat in PetCore.Coat.entries) for (look in listOf(PetCore.Look(), PetCore.Look(night = true), PetCore.Look(fullColour = false))) {
            val pal = CatScene.palette(coat, look)
            assertTrue(CatScene.KEYS.all { it in pal })
            for (p in PetCore.Pose.entries) for (d in CatScene.draws(CatScene.of(p))) {
                d.fill?.let { assertTrue("${p.id} fill $it", it in pal) }
                d.stroke?.let { assertTrue("${p.id} stroke $it", it in pal) }
                assertTrue("${p.id} draws nothing", d.fill != null || d.stroke != null)
                if (d.stroke != null) assertTrue(d.width > 0f)
            }
        }
    }

    @Test fun shadowStaysBlackAtNight() {
        assertEquals(0xFF000000.toInt(), CatScene.palette(PetCore.Coat.CALICO, PetCore.Look(night = true))["shadow"])
    }

    @Test fun poseDifferencesShowInTheScene() {
        fun count(p: PetCore.Pose) = CatScene.shapes(CatScene.of(p)).size
        assertTrue(count(PetCore.Pose.HUNGRY) > count(PetCore.Pose.SIT))      // bowl, open mouth, brows
        assertTrue(count(PetCore.Pose.WORRIED) > count(PetCore.Pose.SIT) - 1)
        assertTrue(CatScene.of(PetCore.Pose.SLEEP).any { it is CatScene.Zed })
        assertTrue(CatScene.of(PetCore.Pose.SIT).none { it is CatScene.Zed })
    }

    @Test fun sleepingEyesAreNotBlinkGroups() {
        fun hasBlink(nodes: List<CatScene.Node>): Boolean = nodes.any {
            (it is CatScene.Group && (it.anim == CatScene.Anim.BLINK || hasBlink(it.children))) ||
                (it is CatScene.Clip && hasBlink(it.children))
        }
        assertTrue(hasBlink(CatScene.of(PetCore.Pose.SIT)))
        assertTrue(!hasBlink(CatScene.of(PetCore.Pose.SLEEP)))
    }
}
