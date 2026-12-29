package com.alroy.pointify

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.Shape
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Synthetic source-only fixture. Compile under the actual signed-source app module
 * (08ebbc47b6254bc463378878641e4b764d94d994). No Android UI, account, IO, network,
 * credential, real payload, or test service. Existing complete codecs are invoked
 * directly rather than substituting any parser.
 *
 * This fixture is NOT a production route, decoder deployment, or an IAM grant.
 * The trusted near-live account incarnation and complete read-time snapshot pair
 * must separately be proven before a real call is even eligible.
 */
class PrivateBackupRecoveryCodecTest {
    private enum class Result { PRESENT, ABSENT_REMOTE, AMBIGUOUS }
    private sealed class Leaf {
        data object Missing : Leaf()
        data object Unavailable : Leaf()
        class Present(val bytes: ByteArray) : Leaf()
    }
    private val account = PrivateCursorAccount("synthetic-fixture", 1234L)
    private val priorTitle = "QA Cross 52478375734"
    private val candidate = "917cd4f1fcfd74f4bc214d7a025b6b571626e7b5671aec6dfa60341265c8fac8"
    private val limit = 768 * 1024
    // Exact published Regular canonical source: 3062dc632.../scripts/firebase_gallery_vector.py,
    // and hosting/render/native_owner_allocation_preflight.py::recipe_digest.
    private val shapes = setOf("Arrow","ClassicArrow","SlimArrow","LinkHand","TextBeam","Dot",
        "Diamond","Ring","Cross","Triangle","ModernDex")

    private fun digest(d: PointerDesign): String? {
        val shape = d.shape.name
        if (d.imageId != null || d.expertRecipe != null || shape !in shapes ||
            d.fill !in -16777216..-1 || d.outline !in -16777216..-1 ||
            d.sizeDp !in 16f..64f || d.strokeDp !in 0f..4f || d.opacity !in .1f..1f ||
            d.hotspotX !in 0f..0.99f || d.hotspotY !in 0f..0.99f) return null
        fun f(value: Float): String {
            require(value.isFinite())
            val normalized = if (value == 0f) 0f else value
            return normalized.toRawBits().toUInt().toString(16).padStart(8,'0')
        }
        // All keys are fixed, values are strictly bounded numbers/allowlisted static shape names.
        // Identical sorted compact ASCII JSON, big-endian float32 bit hex, and domain prefix.
        val canonical = "{\"fill\":${d.fill},\"opacity\":\"${f(d.opacity)}\"," +
            "\"outline\":${d.outline},\"shape\":\"$shape\",\"size\":\"${f(d.sizeDp)}\"," +
            "\"stroke\":\"${f(d.strokeDp)}\",\"x\":\"${f(d.hotspotX)}\",\"y\":\"${f(d.hotspotY)}\"}"
        return MessageDigest.getInstance("SHA-256")
            .digest(("pointify-regular-native-recipe-v1\n" + canonical).toByteArray(Charsets.US_ASCII))
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
    }

    private fun completeArchive(bytes: ByteArray): List<SavedPointer> {
        require(bytes.size in 1..limit)
        // Exact SHA, version, metadata, every recipe and image, complete EOF and preflight.
        return bytes.inputStream().use(StudioBackupFiles::read).metadata.saved
    }

    private fun classify(named: Leaf, current: Leaf, sameSnapshot: Boolean = true,
                         currentIncarnationProven: Boolean = true,
                         binding: PrivateCursorAccount = account): Result {
        if (!sameSnapshot || !currentIncarnationProven) return Result.AMBIGUOUS
        return try {
            val rows = mutableListOf<SavedPointer>()
            when (named) {
                Leaf.Unavailable -> return Result.AMBIGUOUS
                Leaf.Missing -> Unit
                is Leaf.Present -> {
                    require(named.bytes.size in 1..limit)
                    // Every profile, including those not selected: signed outer codec validates
                    // magic, generation, count, unique IDs, names, archive lengths and EOF.
                    val profiles = NamedCursorBank.read(named.bytes, binding)
                    profiles.forEach { rows += completeArchive(it.archive) }
                }
            }
            when (current) {
                Leaf.Unavailable -> return Result.AMBIGUOUS
                Leaf.Missing -> Unit
                is Leaf.Present -> rows += completeArchive(current.bytes)
            }
            var matches = 0
            for (row in rows) {
                val titleMatch = row.name == priorTitle
                val recipeMatch = digest(row.design) == candidate
                if (titleMatch != recipeMatch) return Result.AMBIGUOUS
                if (titleMatch && recipeMatch) matches++
            }
            when (matches) {
                0 -> Result.ABSENT_REMOTE
                1 -> Result.PRESENT
                else -> Result.AMBIGUOUS
            }
        } catch (_: Exception) {
            Result.AMBIGUOUS
        }
    }

    private fun cross() = PointerDesign(
        shape = Shape.valueOf("Cross"), fill = -11828540, outline = -14142134,
        sizeDp = 38f, strokeDp = 3f, opacity = 1f, hotspotX = .5f, hotspotY = .5f,
        imageId = null, defaultScale = 1f, externalScaleOverride = null
    )
    private fun record(name: String = priorTitle, index: Int = 1, design: PointerDesign = cross()) =
        SavedPointer(UUID(0L,index.toLong()).toString(), name, design)
    private fun archive(vararg rows: SavedPointer, version: Int = 1): ByteArray {
        val metadata = StudioBackups.capture(StudioState()).copy(version = version, saved = rows.toList())
        return ByteArrayOutputStream().also { out ->
            StudioBackupFiles.write(out, metadata) { error("Synthetic vector archive must have no image") }
        }.toByteArray()
    }
    private fun bank(vararg archives: ByteArray): ByteArray =
        NamedCursorBank.write(archives.mapIndexed { i, bytes ->
            NamedCursorProfile(UUID(0L,(i+1).toLong()), "Synthetic ${i+1}", bytes)
        }, account)
    private fun present(bytes: ByteArray) = Leaf.Present(bytes)

    @Test fun exactCandidateAcrossAllSignedVersions() {
        for (v in 1..3) {
            val bytes = archive(record(), version = v)
            val decoded = completeArchive(bytes).single()
            assertEquals(candidate, digest(decoded.design))
            assertEquals(Result.PRESENT, classify(present(bank(archive(version=v), bytes)), Leaf.Missing))
        }
    }
    @Test fun searchesAllEightProfiles() {
        val archives = (1..7).map { archive(version = 1) } + archive(record())
        assertEquals(Result.PRESENT, classify(present(bank(*archives.toTypedArray())),Leaf.Missing))
    }
    @Test fun checksLegacyCurrentAndDuplicates() {
        val candidateArchive=archive(record())
        assertEquals(Result.PRESENT, classify(present(bank(archive())),present(candidateArchive)))
        assertEquals(Result.AMBIGUOUS,classify(present(bank(candidateArchive)),present(candidateArchive)))
        assertEquals(Result.AMBIGUOUS,classify(present(bank(candidateArchive,candidateArchive)),Leaf.Missing))
    }
    @Test fun remoteAbsenceIsOnlyCompleteProof() {
        assertEquals(Result.ABSENT_REMOTE,classify(present(bank(archive())),present(archive())))
        assertEquals(Result.AMBIGUOUS,classify(Leaf.Unavailable,Leaf.Missing))
        assertEquals(Result.AMBIGUOUS,classify(Leaf.Missing,Leaf.Unavailable))
    }
    @Test fun conflictsAreNeverAbsence() {
        assertEquals(Result.AMBIGUOUS,classify(present(bank(archive(record(name="Other synthetic design")))),Leaf.Missing))
        assertEquals(Result.AMBIGUOUS,classify(present(bank(archive(record(design=cross().copy(sizeDp=40f))))),Leaf.Missing))
    }
    @Test fun corruptedOrTruncatedArchiveNeverYieldsPositiveOrAbsence() {
        val candidateArchive=archive(record())
        val corrupt=candidateArchive.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
        assertEquals(Result.AMBIGUOUS,classify(present(bank(candidateArchive,corrupt)),Leaf.Missing))
        assertEquals(Result.AMBIGUOUS,classify(present(bank(candidateArchive)),present(candidateArchive.copyOf(candidateArchive.size-1))))
        val outer=bank(candidateArchive)
        assertEquals(Result.AMBIGUOUS,classify(present(outer.copyOf(outer.size-1)),Leaf.Missing))
        assertEquals(Result.AMBIGUOUS,classify(present(outer+byteArrayOf(0)),Leaf.Missing))
    }
    @Test fun archiveRoundtripDoesNotGrantStudioPublicationProvenance() {
        val original = record().copy(createdLocally = true)
        assertEquals(true, original.canPublishFromStudio)
        val decoded = completeArchive(archive(original)).single()
        assertEquals(false, decoded.createdLocally)
        assertEquals(false, decoded.canPublishFromStudio)
        assertEquals(candidate, digest(decoded.design))
        assertEquals(priorTitle, decoded.name)
    }
    @Test fun generationAndSnapshotAmbiguityAlwaysStops() {
        val p=present(bank(archive(record())))
        assertEquals(Result.AMBIGUOUS,classify(p,Leaf.Missing,binding=PrivateCursorAccount("synthetic-fixture",1235L)))
        assertEquals(Result.AMBIGUOUS,classify(p,Leaf.Missing,sameSnapshot=false))
        assertEquals(Result.AMBIGUOUS,classify(p,present(archive()),currentIncarnationProven=false))
        assertEquals(Result.AMBIGUOUS,classify(p,Leaf.Missing,currentIncarnationProven=false))
    }
}
