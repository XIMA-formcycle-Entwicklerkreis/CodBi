package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import de.xima.fc.interfaces.plugin.param.form.IPluginFormPreProcessParams
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression tests for two real frontend failures (both from live logs, both a blank page after
 * EVERY submission through a frontend while the master worked):
 *
 * ```
 * java.io.NotSerializableException: …guard.GuardianFormValidation$SubmissionCheck
 * java.lang.ClassNotFoundException:  …plugin.CodbiGuardianValidationPlugin$execute$1
 *   (both while serializing/deserializing de.xima.fc.mdl.form.FormProcessData)
 * ```
 *
 * FORMCYCLE stores the value returned by an `IPluginFormPreProcess` in the `FormProcessData` that a
 * frontend receives from the master over Simon (plain Java serialization). The object therefore has
 * to be **serializable** AND its class has to be loadable by the frontend's **webapp** classloader —
 * plugin classes are loaded by the plugin classloader there, so any plugin class inside that stream
 * fails with `ClassNotFoundException`. Returning FORMCYCLE's own
 * `PluginGenericFormProcessingRetVal` satisfies both.
 */
class CodbiGuardianValidationPluginSerializationTest {

  private fun params(): IPluginFormPreProcessParams {
    // No request context -> `check()` answers "continue" immediately; nothing else is touched.
    val params = mockk<IPluginFormPreProcessParams>()
    every { params.formRequestContext } returns null
    return params
  }

  @Test
  fun `the return value is a FORMCYCLE class, not a plugin class`() {
    val retVal = CodbiGuardianValidationPlugin().execute(params())

    assertEquals(
        "de.xima.fc.plugin.models.retval.form.PluginGenericFormProcessingRetVal",
        retVal.javaClass.name,
        "the stream sent to a frontend must not contain plugin classes (wrong classloader there)")
  }

  @Test
  fun `the return value survives a serialization round trip`() {
    val retVal = CodbiGuardianValidationPlugin().execute(params())

    assertTrue(retVal.continueProcessing)
    assertTrue(retVal.sessionAttributeMap.isEmpty())

    val bytes = ByteArrayOutputStream()
    ObjectOutputStream(bytes).use { it.writeObject(retVal) }
    assertTrue(bytes.size() > 0, "the return value must be serializable for the frontend transport")

    val read = ObjectInputStream(bytes.toByteArray().inputStream()).use { it.readObject() }
    assertEquals(retVal.javaClass.name, read.javaClass.name)
    assertEquals(true, (read as de.xima.fc.interfaces.plugin.retval.form.IPluginFormPreProcessRetVal).continueProcessing)
  }
}
