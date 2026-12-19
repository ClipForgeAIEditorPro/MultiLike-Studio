package com.streamstudio.lab

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneDiagnosticsHistoryStoreTest {
    @Test
    fun keepsAtMostConfiguredNumberOfSamplesAndPublishesOnlyOnCompletion() {
        val file = File.createTempFile("multilike-diagnostics", ".log")
        try {
            val store = SceneDiagnosticsHistoryStore(file, maxRecords = 2)
            store.reset()

            assertTrue(store.append(1_000L, "snapshot one"))
            assertTrue(store.append(4_000L, "snapshot two"))
            assertFalse(store.append(7_000L, "snapshot three"))

            assertTrue(store.export().contains("No hay un registro"))
            assertTrue(store.complete())

            val report = store.export()
            assertTrue(report.contains("Muestras: 2/2"))
            assertTrue(report.contains("timestamp_ms=1000"))
            assertTrue(report.contains("timestamp_ms=4000"))
            assertFalse(report.contains("timestamp_ms=7000"))
        } finally {
            file.delete()
            File(file.parentFile, file.name + ".pending").delete()
        }
    }

    @Test
    fun resetStartsANewIndependentSessionAndRemovesPreviousReport() {
        val file = File.createTempFile("multilike-diagnostics", ".log")
        try {
            val store = SceneDiagnosticsHistoryStore(file, maxRecords = 10)
            store.reset()
            store.append(1_000L, "previous session")
            assertTrue(store.complete())

            store.reset()
            assertTrue(store.export().contains("No hay un registro"))
            store.append(2_000L, "new session")
            assertTrue(store.export().contains("No hay un registro"))
            assertTrue(store.complete())

            val report = store.export()
            assertFalse(report.contains("previous session"))
            assertTrue(report.contains("new session"))
            assertTrue(report.contains("timestamp_ms=2000"))
        } finally {
            file.delete()
            File(file.parentFile, file.name + ".pending").delete()
        }
    }

    @Test
    fun exportsClearMessageWhenNoSessionExists() {
        val file = File.createTempFile("multilike-diagnostics", ".log")
        try {
            val store = SceneDiagnosticsHistoryStore(file)
            store.reset()
            assertTrue(store.export().contains("No hay un registro"))
            assertFalse(store.complete())
        } finally {
            file.delete()
            File(file.parentFile, file.name + ".pending").delete()
        }
    }

    @Test
    fun refusesNewSamplesAfterSessionIsFinalized() {
        val file = File.createTempFile("multilike-diagnostics", ".log")
        try {
            val store = SceneDiagnosticsHistoryStore(file, maxRecords = 10)
            store.reset()
            assertTrue(store.append(1_000L, "final sample"))
            assertTrue(store.complete())
            assertFalse(store.append(4_000L, "must not alter finalized report"))
            assertTrue(store.export().contains("timestamp_ms=1000"))
            assertFalse(store.export().contains("timestamp_ms=4000"))
        } finally {
            file.delete()
            File(file.parentFile, file.name + ".pending").delete()
        }
    }
}
