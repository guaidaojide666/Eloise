package com.eloise.app.core

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.eloise.app.core.character.*
import com.eloise.app.core.storage.ProviderSettingsStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.zip.*

class CharacterRepositoryTest {
    @Test fun fiveBuiltinsAreAlphabeticalButDefaultAndInvalidSelectionRemainEloise() {
        assertEquals(listOf("Aurora","Eloise","Ikeda","Olivia","Ursula"),CompanionProfile.entries.map{it.displayName})
        assertEquals("eloise",com.eloise.app.core.storage.AppConfigurationState().selectedCompanionId)
        assertEquals(CompanionProfile.ELOISE,CompanionProfile.resolve("unknown"))
        assertEquals("zh-CN-XiaoxiaoNeural",CompanionProfile.OLIVIA.voiceId)
        assertTrue(CompanionProfile.OLIVIA.setting.isEmpty());assertTrue(CompanionProfile.OLIVIA.builtIn)
    }
    @get:Rule val temp=TemporaryFolder()
    private fun fixture(normalize:(ByteArray,Boolean)->ByteArray={b,_->b}):Triple<CharacterRepository,ProviderSettingsStore,CoroutineScope>{
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val folder=temp.newFolder()
        val store=ProviderSettingsStore(PreferenceDataStoreFactory.create(scope=scope,produceFile={File(folder,"roles.preferences_pb")}))
        return Triple(CharacterRepository(File(folder,"images"),store,normalize),store,scope)
    }
    private fun zip(entries:Map<String,ByteArray>):ByteArray=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{z->entries.forEach{(name,bytes)->z.putNextEntry(ZipEntry(name));z.write(bytes);z.closeEntry()}}}.toByteArray()
    @Test fun portablePackageIncludesBothImagesAndAllCustomFieldsWithoutGlobalSettings()=runBlocking {
        val (repo,store,scope)=fixture()
        try {
            store.update{it.copy(spokenLevel=5,selectedCompanionId="ursula")}
            val role=repo.save(null,"Mira","A thoughtful friend","Enjoys astronomy.","en-US-JennyNeural",byteArrayOf(1,2),byteArrayOf(3,4))
            val bytes=ByteArrayOutputStream().also{repo.export(it)}.toByteArray()
            val text=ZipInputStream(bytes.inputStream()).use{z->check(z.nextEntry.name=="manifest.json");z.readBytes().toString(Charsets.UTF_8)}
            assertFalse(text.contains("spokenLevel"));assertFalse(text.contains("connections"));assertFalse(text.contains("credentialAlias"))
            assertTrue(text.contains("Enjoys astronomy."));assertFalse(text.contains(CompanionProfile.ELOISE.setting))
            assertEquals(1,repo.import(bytes.inputStream()))
            val after=store.state.first()
            assertEquals(2,after.customCharacters.size);assertEquals(5,after.spokenLevel);assertEquals("ursula",after.selectedCompanionId)
            val imported=after.customCharacters.first{it.id!=role.id}
            assertEquals(role.name,imported.name);assertEquals(role.description,imported.description);assertEquals(role.setting,imported.setting);assertEquals(role.voiceId,imported.voiceId)
            assertNotEquals(role.avatarFile,imported.avatarFile);assertArrayEquals(byteArrayOf(1,2),repo.image(imported.avatarFile).readBytes())
            assertArrayEquals(byteArrayOf(3,4),repo.image(imported.backgroundFile).readBytes())
        }finally{scope.coroutineContext.job.cancelAndJoin()}
    }
    @Test fun builtinsCannotBeEditedDeletedOrExported()=runBlocking {
        val (repo,_,scope)=fixture()
        try {
            assertTrue(runCatching{repo.save("eloise","Override","x","x","en-US-JennyNeural",byteArrayOf(1),byteArrayOf(2))}.isFailure)
            assertTrue(runCatching{repo.delete("ursula")}.isFailure)
            assertTrue(runCatching{repo.export(ByteArrayOutputStream(),setOf("eloise"))}.isFailure)
            val avatar="00000000-0000-0000-0000-000000000000.jpg"
            val background="00000000-0000-0000-0000-000000000001.jpg"
            val forged="""{"format":"eloise.characters","version":1,"characters":[{"id":"eloise","name":"Override","description":"x","setting":"x","voiceId":"en-US-JennyNeural","avatarFile":"$avatar","backgroundFile":"$background"}]}"""
            assertTrue(runCatching{repo.import(zip(mapOf("manifest.json" to forged.toByteArray(),"images/$avatar" to byteArrayOf(1),"images/$background" to byteArrayOf(2))).inputStream())}.isFailure)
            assertEquals("en-US-AvaNeural",CompanionProfile.ELOISE.voiceId)
            assertEquals("zh-CN-XiaoyiNeural",CompanionProfile.URSULA.voiceId)
        }finally{scope.coroutineContext.job.cancelAndJoin()}
    }
    @Test fun imageFailureAndInvalidMetadataCannotPartiallySaveOrImport()=runBlocking {
        val (source,_,sourceScope)=fixture()
        val (repo,store,scope)=fixture{b,_->require(b.first().toInt()!=9){"Invalid image"};b}
        try {
            source.save(null,"Mira","Friend","Setting","en-US-JennyNeural",byteArrayOf(1),byteArrayOf(9))
            val bytes=ByteArrayOutputStream().also{source.export(it)}.toByteArray()
            assertTrue(runCatching{repo.import(bytes.inputStream())}.isFailure)
            assertTrue(store.state.first().customCharacters.isEmpty());assertTrue(repo.directory.listFiles().orEmpty().isEmpty())
            assertTrue(runCatching{repo.save(null,"","Friend","Setting","en-US-JennyNeural",byteArrayOf(1),byteArrayOf(2))}.isFailure)
            assertTrue(runCatching{repo.save(null,"Long voice","Friend","Setting","en-US-"+"A".repeat(129)+"Neural",byteArrayOf(1),byteArrayOf(2))}.isFailure)
            assertTrue(repo.directory.listFiles().orEmpty().isEmpty())
        }finally{scope.coroutineContext.job.cancelAndJoin();sourceScope.coroutineContext.job.cancelAndJoin()}
    }
    @Test fun hostileArchivePathsAndOversizedEntriesAreRejectedBeforeMutation()=runBlocking {
        val (repo,store,scope)=fixture()
        try {
            assertTrue(runCatching{repo.import(zip(mapOf("../outside.jpg" to byteArrayOf(1))).inputStream())}.isFailure)
            assertTrue(runCatching{repo.import(zip(mapOf("images/00000000-0000-0000-0000-000000000000.jpg" to ByteArray(CharacterImages.MAX_BYTES+1))).inputStream())}.isFailure)
            assertTrue(store.state.first().customCharacters.isEmpty());assertTrue(repo.directory.listFiles().orEmpty().isEmpty())
        }finally{scope.coroutineContext.job.cancelAndJoin()}
    }
    @Test fun deletingSelectedCustomRoleFallsBackWithoutDeletingOtherCharacters()=runBlocking {
        val (repo,store,scope)=fixture()
        try {
            val one=repo.save(null,"One","Friend","Setting","en-US-JennyNeural",byteArrayOf(1),byteArrayOf(2))
            val two=repo.save(null,"Two","Friend","Setting","zh-CN-XiaoyiNeural",byteArrayOf(3),byteArrayOf(4))
            store.update{it.copy(selectedCompanionId=one.id)};repo.delete(one.id)
            assertEquals("eloise",store.state.first().selectedCompanionId);assertEquals(listOf(two),store.state.first().customCharacters)
        }finally{scope.coroutineContext.job.cancelAndJoin()}
    }
}
