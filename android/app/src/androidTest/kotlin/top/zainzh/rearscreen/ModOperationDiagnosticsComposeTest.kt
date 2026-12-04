package top.zainzh.rearscreen

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.zainzh.rearscreen.platform.mods.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exercises real Mod verification/runtime boundaries and the existing diagnostics share route. */
class ModOperationDiagnosticsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = compose.activity
    private val appContext get() = context.applicationContext
    private lateinit var store: ModPackageStoreTestSession
    private var broker: ModEventBroker? = null
    private lateinit var productionBefore: ModStoreTestSnapshot

    @After fun cleanup() {
        broker?.close()
        if (::store.isInitialized) store.close()
        if (::productionBefore.isInitialized) {
            assertEquals(productionBefore, ModPackageStore.productionSnapshotForTest(appContext))
        }
    }

    @Test fun verificationRejectionAndIsolatedRuntimeFailureReachExistingShareFileProvider() {
        productionBefore = ModPackageStore.productionSnapshotForTest(appContext)

        val raw = instrumentation.context.assets.open("platform/mods/generic-counter.zip").use { it.readBytes() }
        val invalidSignature = readModTestEntries(raw).also { entries ->
            val signature = entries.getValue("manifest.sig")
            signature[0] = (signature[0].toInt() xor 1).toByte()
        }
        val verificationOperationId = ModOperationDiagnostics.newOperationId()
        val failure = assertThrows(ModPackageException::class.java) {
            ModOperationDiagnostics.verifyPackage(context, zip(invalidSignature), verificationOperationId)
        }
        assertEquals(ModPackageError.INVALID_SIGNATURE, failure.code)

        val failingArchive = runtimeFailureArchive(raw)
        val verified = ModPackageReader.read(failingArchive.inputStream())
        store = ModPackageStoreTestSession.create(appContext, "module-diagnostics-${System.nanoTime()}")
        val installed = store.install(failingArchive,
            ModInstallDecision(verified.authorFingerprint, verified.requiredCapabilities.map { it.name }.toSet()))
        store.setEnabled(installed.id, true)

        val runtimeReady = CountDownLatch(1)
        val runtimeFailed = CountDownLatch(1)
        val listener = object : ModBrokerListener {
            override fun onReady(modId: String, model: ModPersistedModel) { runtimeReady.countDown() }
            override fun onModelCommitted(modId: String, eventId: String?, model: ModPersistedModel) = Unit
            override fun onError(modId: String, code: String, message: String) { runtimeFailed.countDown() }
            override fun onEffectRequested(modId: String, eventId: String) = Unit
        }
        broker = ModEventBroker(appContext, ModEffectDispatcher { _, _, _ -> }).apply {
            testStoreStorage = store.storage
        }
        broker!!.open(installed.id, Executor { it.run() }, listener, visible = true)
        assertTrue("isolated runtime initialized successfully", runtimeReady.await(10, TimeUnit.SECONDS))
        assertTrue("host accepted a real Mod event", broker!!.submitEvent(installed.id, "counter.increment", JSONObject()))
        assertTrue("isolated runtime reported its actual reducer failure", runtimeFailed.await(10, TimeUnit.SECONDS))

        val diagnostics = NativeStrings.get(context, "diagnostics")
        compose.onNodeWithContentDescription(NativeStrings.get(context, "nav_settings")).performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText(diagnostics))
        compose.onNodeWithText(diagnostics).performClick()
        val shareLabel = context.getString(R.string.compat_share)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(shareLabel).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(shareLabel).assertIsDisplayed().performClick()

        val reportFile = File(context.cacheDir, "diagnostics/Yingqiao-compatibility.json")
        compose.waitUntil(5_000) { reportFile.isFile && reportFile.length() > 0 }
        val report = JSONObject(reportFile.readText())
        val records = report.getJSONObject("failureRecords").getJSONArray("records")
        val verification = (0 until records.length()).map(records::getJSONObject)
            .first { it.getString("operationId") == verificationOperationId }
        assertEquals("mod_manager", verification.getString("entry"))
        assertEquals("mod_package_verify", verification.getString("stage"))
        assertEquals("rejected", verification.getString("outcome"))
        assertEquals("mod_signature_invalid", verification.getString("reason"))
        val runtimeRecord = (0 until records.length()).map(records::getJSONObject).first {
            it.getString("feature") == "mod" && it.getString("stage") == "mod_runtime" &&
                it.getString("outcome") == "failed" && it.getString("reason") == "mod_runtime_script_error"
        }
        assertTrue("diagnostics contain no module identifier", !report.toString().contains(installed.id))
        assertTrue("diagnostics contain no module name", !report.toString().contains("Private Module Name"))
        assertTrue("diagnostics contain no script text", !report.toString().contains("private-script-output"))

        val uri = androidx.core.content.FileProvider.getUriForFile(context,
            "${BuildConfig.APPLICATION_ID}.updates", reportFile)
        context.contentResolver.openInputStream(uri).use { input ->
            assertNotNull(input)
            val shared = JSONObject(input!!.bufferedReader().readText())
            val sharedRecords = shared.getJSONObject("failureRecords").getJSONArray("records")
            assertTrue((0 until sharedRecords.length()).map(sharedRecords::getJSONObject)
                .any { it.getString("operationId") == verificationOperationId })
            assertTrue((0 until sharedRecords.length()).map(sharedRecords::getJSONObject)
                .any { it.getString("operationId") == runtimeRecord.getString("operationId") })
        }
    }

    private fun runtimeFailureArchive(base: ByteArray): ByteArray {
        val entries = readModTestEntries(base)
        val script = "globalThis.__remrss = { init() { return { count: 0 }; }, reduce({ state }) { throw new Error('private-script-output'); } };"
            .toByteArray()
        entries["main.js"] = script
        val manifest = JSONObject(entries.getValue("manifest.json").decodeToString())
            .put("id", "test.module.runtimefailure")
            .put("name", "Private Module Name")
        val payloads = manifest.getJSONArray("payloads")
        for (index in 0 until payloads.length()) {
            val payload = payloads.getJSONObject(index)
            if (payload.getString("path") == "main.js") {
                payload.put("bytes", script.size).put("sha256", manifestDigest(script))
            }
        }
        return signModTestArchive(manifest, entries)
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { archive ->
            entries.forEach { (path, contents) ->
                archive.putNextEntry(ZipEntry(path))
                archive.write(contents)
                archive.closeEntry()
            }
        }
    }.toByteArray()
}
