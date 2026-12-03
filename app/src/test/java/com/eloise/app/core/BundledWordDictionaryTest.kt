package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.serialization.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BundledWordDictionaryTest {
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun raw(vararg entries:DictionaryEntry)=EloiseJson.instance.encodeToString(entries.toList())
    @Test fun allBundledShardsMatchManifestAndExactlyCoverExistingWordbooks(){
        val source=Json.parseToJsonElement(File(assets,"dictionary/sources.json").readText()).jsonObject
        val union=listOf("cet4","cet6","ielts","toefl","graduate").flatMap{EloiseJson.instance.decodeFromString<List<BookWord>>(File(assets,"wordbooks/$it.json").readText())}.map{it.word}.toSet()
        val entries=('a'..'z').flatMap{letter->
            val bytes=File(assets,"dictionary/$letter.json").readBytes();val manifest=source.getValue("shards").jsonObject.getValue(letter.toString()).jsonObject
            assertEquals(manifest.getValue("sha256").jsonPrimitive.content,Hashing.sha256Hex(bytes))
            assertEquals(manifest.getValue("bytes").jsonPrimitive.int,bytes.size)
            EloiseJson.instance.decodeFromString<List<DictionaryEntry>>(bytes.toString(Charsets.UTF_8)).onEach{it.validated();assertEquals(letter,it.word.first())}
        }
        assertEquals(10681,entries.size);assertEquals(union,entries.map{it.word}.toSet())
        assertEquals(10312,entries.count{it.phonetic.isNotBlank()});assertEquals(10638,entries.count{it.senses.isNotEmpty()});assertEquals(8290,entries.count{it.forms.isNotEmpty()})
        assertEquals(DictionarySource.revision,source.getValue("revision").jsonPrimitive.content)
        assertEquals(source.getValue("licenseSha256").jsonPrimitive.content,Hashing.sha256Hex(File(assets,"licenses/ecdict/LICENSE.txt").readBytes()))
    }
    @Test fun sourcePhoneticDefinitionsAndIrregularFormsArePreservedWithoutGuessing()=runBlocking{
        val dictionary=BundledWordDictionary(readAsset={File(assets,it).readText()})
        val coffee=dictionary.lookup("coffee")!!;assertEquals("'kɒfi",coffee.phonetic);assertEquals("coffees",coffee.forms["s"])
        assertEquals("n. a beverage consisting of an infusion of ground coffee beans",coffee.senses.first())
        val go=dictionary.lookup("go")!!;assertEquals("went",go.forms["p"]);assertEquals("gone",go.forms["d"])
        assertEquals(45,dictionary.lookup("draws")!!.senses.size)
        assertNull(dictionary.lookup("xylophonically"))
    }
    @Test fun lookupLoadsOnlyOneLetterAndCacheRetainsAtMostTwoLetters()=runBlocking{
        val calls=mutableListOf<String>()
        val dictionary=BundledWordDictionary(readAsset={path->calls+=path;when(path){"dictionary/c.json"->raw(DictionaryEntry("coffee"));"dictionary/a.json"->raw(DictionaryEntry("act"));else->raw(DictionaryEntry("book"))}})
        dictionary.lookup("coffee");dictionary.lookup("coffee");dictionary.lookup("cold");assertEquals(listOf("dictionary/c.json"),calls)
        dictionary.lookup("act");dictionary.lookup("book");dictionary.lookup("coffee")
        assertEquals(listOf("dictionary/c.json","dictionary/a.json","dictionary/b.json","dictionary/c.json"),calls)
    }
    @Test fun invalidLookupNeverReadsAssetsAndThereIsNoAutomaticStemOrTypoCorrection()=runBlocking{
        var reads=0;val dictionary=BundledWordDictionary(readAsset={reads++;raw(DictionaryEntry("coffee"))})
        for(word in listOf("../key","Coffee","two words",""))assertTrue(runCatching{dictionary.lookup(word)}.isFailure)
        assertEquals(0,reads);assertNull(dictionary.lookup("cofee"));assertNull(dictionary.lookup("coffees"));assertEquals(1,reads)
    }
    @Test fun brokenReadIsNotCachedAndCanBeRetriedWithoutExposingUnrelatedContent()=runBlocking{
        var calls=0;val dictionary=BundledWordDictionary(readAsset={calls++;if(calls==1)error("private error")else raw(DictionaryEntry("coffee"))})
        assertTrue(runCatching{dictionary.lookup("coffee")}.isFailure);assertEquals("coffee",dictionary.lookup("coffee")!!.word);assertEquals(2,calls)
    }
    @Test fun wrongLetterDuplicateMalformedAndOversizedShardsAreRejectedBeforeCaching()=runBlocking{
        for(bad in listOf("not json",raw(DictionaryEntry("book")),raw(DictionaryEntry("coffee"),DictionaryEntry("coffee"))," ".repeat(2*1024*1024+1))){
            var calls=0;val dictionary=BundledWordDictionary(readAsset={calls++;if(calls==1)bad else raw(DictionaryEntry("coffee"))})
            assertTrue(runCatching{dictionary.lookup("coffee")}.isFailure);assertNotNull(dictionary.lookup("coffee"));assertEquals(2,calls)
        }
    }
    @Test fun referenceValidationRejectsUnboundedOrControlDataAndUnknownFormCodes(){
        for(entry in listOf(DictionaryEntry("coffee",phonetic="a".repeat(121)),DictionaryEntry("coffee",senses=listOf("bad\u0000data")),DictionaryEntry("coffee",senses=List(65){"sense"}),DictionaryEntry("coffee",senses=List(3){"x".repeat(3000)}),DictionaryEntry("coffee",forms=mapOf("1" to "s")),DictionaryEntry("coffee",forms=mapOf("p" to "")))){
            assertTrue(runCatching{entry.validated()}.isFailure)
        }
        DictionaryEntry("coffee").validated()
    }
    @Test fun licenseIsBundledAndFailuresReturnOnlySafeFallback()=runBlocking{
        assertTrue(BundledWordDictionary(readAsset={File(assets,it).readText()}).license().startsWith("MIT License"))
        val safe=BundledWordDictionary(readAsset={error("private response")}).license();assertFalse(safe.contains("private"));assertTrue(safe.contains("许可暂不可用"))
    }
}
