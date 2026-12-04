package io.github.erikfrish.herdline.core

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The generated [Contracts] against `contracts/constants.json` and the literals the app still carries. */
class ContractsTest {
    private val json: JSONObject = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "contracts/constants.json") }
        .first { it.isFile }
        .let { JSONObject(it.readText()) }

    private fun JSONArray.strings() = List(length()) { getString(it) }

    @Test
    fun the_generated_object_is_the_json() {
        assertEquals(json.getJSONObject("extension").getLong("version"), Contracts.EXTENSION_VERSION)
        val limits = json.getJSONObject("limits")
        assertEquals(limits.getLong("client_line_max"), Contracts.LIMITS_CLIENT_LINE_MAX)
        assertEquals(limits.getLong("host_line_max"), Contracts.LIMITS_HOST_LINE_MAX)
        assertEquals(limits.getLong("image_bytes"), Contracts.LIMITS_IMAGE_BYTES)
        assertEquals(limits.getLong("commands_max"), Contracts.LIMITS_COMMANDS_MAX)
        assertEquals(limits.getLong("models_max"), Contracts.LIMITS_MODELS_MAX)
        assertEquals(limits.getLong("sidecar_max"), Contracts.LIMITS_SIDECAR_MAX)
        assertEquals(json.getJSONObject("ingress").getString("dir_name"), Contracts.INGRESS_DIR_NAME)
        assertEquals(json.getJSONObject("ingress").getString("custom_type"), Contracts.INGRESS_CUSTOM_TYPE)
        assertEquals(json.getJSONObject("ingress").getLong("wire_version"), Contracts.INGRESS_WIRE_VERSION)
        assertEquals(json.getJSONArray("image_mime_types").strings(), Contracts.IMAGE_MIME_TYPES)
        assertEquals(json.getJSONArray("hook_files").strings(), Contracts.HOOK_FILES)
        assertEquals(json.getJSONArray("hook_entry_points").strings(), Contracts.HOOK_ENTRY_POINTS)
        assertEquals(json.getJSONArray("label_keys").strings(), Contracts.LABEL_KEYS)
        assertEquals(json.getJSONArray("refusal_reasons").strings(), Contracts.REFUSAL_REASONS)
        assertEquals(json.getJSONObject("wire_ops").getJSONArray("control").strings(), Contracts.WIRE_OPS_CONTROL)
        assertEquals(json.getJSONObject("wire_ops").getJSONArray("full").strings(), Contracts.WIRE_OPS_FULL)
        assertEquals(json.getJSONObject("wire_ops").getJSONArray("basic").strings(), Contracts.WIRE_OPS_BASIC)
        assertEquals(json.getJSONObject("app_ops").getJSONArray("ingress").strings(), Contracts.APP_OPS_INGRESS)
        assertEquals(json.getJSONObject("app_ops").getJSONArray("control").strings(), Contracts.APP_OPS_CONTROL)
    }

    @Test
    fun the_builtin_command_names_are_the_bundled_list() {
        // The extension types only names it knows; the picker offers the bundled list: one set.
        val bundled = JSONArray(Contracts::class.java.getResourceAsStream("/omp/builtins.json")!!.use { it.readBytes().decodeToString() })
        val names = List(bundled.length()) { bundled.getJSONObject(it).getString("name") }
        assertEquals(names, Contracts.OMP_BUILTINS)
        assertEquals(json.getJSONArray("omp_builtins").strings(), Contracts.OMP_BUILTINS)
        assertEquals(json.getJSONArray("omp_terminal_only").strings(), Contracts.OMP_TERMINAL_ONLY)
        org.junit.Assert.assertTrue(Contracts.OMP_BUILTINS.containsAll(Contracts.OMP_TERMINAL_ONLY))
    }

    @Test
    fun the_image_literals_are_the_contracts() {
        for (mime in Contracts.IMAGE_MIME_TYPES) assertEquals(mime, AttachmentKind.IMAGE, attachmentKind(mime))
        assertEquals(AttachmentKind.FILE, attachmentKind("application/pdf"))
        assertEquals(Contracts.LIMITS_IMAGE_BYTES, AttachmentKind.IMAGE.limit)
    }
}
