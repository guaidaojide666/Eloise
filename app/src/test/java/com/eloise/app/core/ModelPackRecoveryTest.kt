package com.eloise.app.core

import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.Hashing
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelPackRecoveryTest {
    @get:Rule val temp=TemporaryFolder()
    private val bytes=ByteArray(64*1024){(it%127).toByte()}
    private fun spec(server:MockWebServer)=ModelPackSpec("test_pack","Test","Fixture",1,"1.0",listOf(ModelPackArtifact("model.bin",server.url("/model").toString(),Hashing.sha256Hex(bytes),bytes.size.toLong())))
    private fun part(root:File)=File(root,".staging/test_pack_1.0/model.bin.part")
    private fun full()=MockResponse().setBody(Buffer().write(bytes))
    private fun range(offset:Int)=MockResponse().setResponseCode(206).setHeader("Content-Range","bytes $offset-${bytes.size-1}/${bytes.size}").setBody(Buffer().write(bytes.copyOfRange(offset,bytes.size)))
    private fun verified(manager:ModelPackManager,spec:ModelPackSpec):File=manager.installedDirectory(spec)!!.apply{assertArrayEquals(bytes,File(this,"model.bin").readBytes())}

    @Test fun resetDuringResponseResumesFromActualWrittenPrefix():Unit=runBlocking {
        MockWebServer().use{server->
            server.dispatcher=object:Dispatcher(){override fun dispatch(request:RecordedRequest):MockResponse {
                val offset=request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                return if(offset==null)full().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else range(offset)
            }}
            server.start();val root=temp.newFolder();val spec=spec(server);val manager=ModelPackManager(root,OkHttpClient())
            assertTrue(manager.downloadAndInstall(spec).isSuccess);verified(manager,spec)
            assertNull(server.takeRequest().getHeader("Range"));val resume=server.takeRequest().getHeader("Range")!!
            assertTrue(resume.removePrefix("bytes=").removeSuffix("-").toLong() in 1 until bytes.size.toLong())
            assertEquals(2,server.requestCount)
        }
    }
    @Test fun protocolResetRetriesWithNoEffectOnConfiguredClientProtocols():Unit=runBlocking {
        MockWebServer().use{server->server.enqueue(full());server.start()
            val count=AtomicInteger();val client=OkHttpClient.Builder().addInterceptor{chain->if(count.incrementAndGet()==1)throw IOException("stream was reset: PROTOCOL_ERROR");chain.proceed(chain.request())}.build()
            val protocols=client.protocols;val spec=spec(server);val manager=ModelPackManager(temp.newFolder(),client)
            assertTrue(manager.downloadAndInstall(spec).isSuccess);assertEquals(2,count.get());assertEquals(protocols,client.protocols);verified(manager,spec)
        }
    }
    @Test fun ignoredRangeRestartsFromZeroRatherThanAppendingWholeFile():Unit=runBlocking {
        MockWebServer().use{server->server.enqueue(full());server.start();val root=temp.newFolder();val spec=spec(server)
            part(root).apply{parentFile!!.mkdirs();writeBytes(bytes.copyOfRange(0,500))}
            val manager=ModelPackManager(root,OkHttpClient());assertTrue(manager.downloadAndInstall(spec).isSuccess);verified(manager,spec)
            assertEquals("bytes=500-",server.takeRequest().getHeader("Range"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun invalidRangeOrPremature416DiscardsPrefixAndRetriesCleanly():Unit=runBlocking {
        for(code in listOf(206,416))MockWebServer().use{server->
            server.enqueue(MockResponse().setResponseCode(code).setHeader("Content-Range","bytes 5-9/10").setBody("wrong"));server.enqueue(full());server.start()
            val root=temp.newFolder();part(root).apply{parentFile!!.mkdirs();writeBytes(bytes.copyOfRange(0,500))}
            val spec=spec(server);val manager=ModelPackManager(root,OkHttpClient());assertTrue(manager.downloadAndInstall(spec).isSuccess);verified(manager,spec)
            assertEquals("bytes=500-",server.takeRequest().getHeader("Range"));assertNull(server.takeRequest().getHeader("Range"));assertEquals(2,server.requestCount)
        }
    }
    @Test fun invalidRangeAtZeroAndWrongDeclaredLengthNeverInstall():Unit=runBlocking {
        for(response in listOf(MockResponse().setResponseCode(206).setHeader("Content-Range","bytes 1-5/6").setBody("wrong"),MockResponse().setBody("short")))
            MockWebServer().use{server->server.enqueue(response);server.start();val spec=spec(server);val manager=ModelPackManager(temp.newFolder(),OkHttpClient())
                assertTrue(manager.downloadAndInstall(spec).isFailure);assertNull(manager.installedDirectory(spec));assertEquals(1,server.requestCount)
            }
    }
    @Test fun unknownLengthOverrunAndHashMismatchAreDiscardedWithoutAutomaticRetry():Unit=runBlocking {
        for(response in listOf(MockResponse().setChunkedBody(Buffer().write(bytes+byteArrayOf(1)),1024),MockResponse().setBody(Buffer().write(ByteArray(bytes.size){7}))))
            MockWebServer().use{server->server.enqueue(response);server.start();val root=temp.newFolder();val spec=spec(server);val manager=ModelPackManager(root,OkHttpClient())
                assertTrue(manager.downloadAndInstall(spec).isFailure);assertNull(manager.installedDirectory(spec));assertEquals(1,server.requestCount)
                assertFalse(part(root).exists())
            }
    }
    @Test fun temporaryHttpFailuresHaveThreeAttemptBudget():Unit=runBlocking {
        MockWebServer().use{server->repeat(3){server.enqueue(MockResponse().setResponseCode(503))};server.start()
            val spec=spec(server);val manager=ModelPackManager(temp.newFolder(),OkHttpClient())
            assertTrue(manager.downloadAndInstall(spec).isFailure);assertEquals(3,server.requestCount);assertFalse(manager.isPackReady(spec.id))
        }
        MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(502));server.enqueue(full());server.start()
            val spec=spec(server);val manager=ModelPackManager(temp.newFolder(),OkHttpClient());assertTrue(manager.downloadAndInstall(spec).isSuccess);assertEquals(2,server.requestCount)
        }
    }
    @Test fun authenticationRateLimitMissingFileAndCertificateFailuresDoNotRetry():Unit=runBlocking {
        for(code in listOf(401,403,404,429))MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(code));server.start()
            assertTrue(ModelPackManager(temp.newFolder(),OkHttpClient()).downloadAndInstall(spec(server)).isFailure);assertEquals(1,server.requestCount)}
        MockWebServer().use{server->server.start();val count=AtomicInteger();val client=OkHttpClient.Builder().addInterceptor{count.incrementAndGet();throw SSLHandshakeException("test certificate failure")}.build()
            assertTrue(ModelPackManager(temp.newFolder(),client).downloadAndInstall(spec(server)).isFailure);assertEquals(1,count.get())}
    }
    @Test fun pauseCancelsWaitingHeadersRejectsDuplicateAndAllowsFreshResume():Unit=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));server.start()
            val spec=spec(server);val manager=ModelPackManager(temp.newFolder(),OkHttpClient.Builder().readTimeout(60,TimeUnit.SECONDS).build())
            val first=async(Dispatchers.Default){manager.downloadAndInstall(spec)}
            assertNotNull(server.takeRequest(5,TimeUnit.SECONDS));assertTrue(manager.downloadAndInstall(spec).isFailure)
            manager.pauseDownload(spec.id);withTimeout(3000){assertTrue(runCatching{first.await()}.exceptionOrNull() is CancellationException)}
            assertTrue(manager.states.value[spec.id] is ModelPackState.Failed);assertEquals(1,server.requestCount)
            server.enqueue(full());assertTrue(manager.downloadAndInstall(spec).isSuccess);verified(manager,spec)
        }
    }
    @Test fun pauseWhileBodyIsStalledClosesWriterBeforeResumingSameFile():Unit=runBlocking {
        MockWebServer().use{server->server.enqueue(full().throttleBody(1024,2,TimeUnit.SECONDS));server.start()
            val root=temp.newFolder();val spec=spec(server);val manager=ModelPackManager(root,OkHttpClient.Builder().readTimeout(60,TimeUnit.SECONDS).build())
            val job=async(Dispatchers.Default){manager.downloadAndInstall(spec)}
            withTimeout(5000){manager.states.first{(it[spec.id] as? ModelPackState.Downloading)?.bytesDownloaded?.let{n->n>0}==true}}
            manager.pauseDownload(spec.id);withTimeout(1000){assertTrue(runCatching{job.await()}.exceptionOrNull() is CancellationException)}
            val offset=part(root).length();assertTrue(offset in 1 until bytes.size.toLong());delay(50);assertEquals(offset,part(root).length())
            server.enqueue(range(offset.toInt()));assertTrue(manager.downloadAndInstall(spec).isSuccess);verified(manager,spec)
            server.takeRequest();assertEquals("bytes=$offset-",server.takeRequest().getHeader("Range"))
        }
    }
    @Test fun verifiedEarlierArtifactIsReusedAfterAnotherFileFails():Unit=runBlocking {
        MockWebServer().use{server->server.enqueue(full());repeat(3){server.enqueue(MockResponse().setResponseCode(503))};server.start()
            val root=temp.newFolder();val first=spec(server);val spec=first.copy(artifacts=first.artifacts+first.artifacts.single().copy(relativeFileName="other.bin",downloadUrl=server.url("/other").toString()))
            val manager=ModelPackManager(root,OkHttpClient());assertTrue(manager.downloadAndInstall(spec).isFailure)
            server.enqueue(full());assertTrue(manager.downloadAndInstall(spec).isSuccess)
            assertEquals(listOf("/model","/other","/other","/other","/other"),(0..4).map{server.takeRequest().path})
            assertArrayEquals(bytes,File(manager.installedDirectory(spec),"other.bin").readBytes())
        }
    }
    @Test fun invalidPathsCannotEscapeModelRoot():Unit=runBlocking {
        MockWebServer().use{server->server.start();val manager=ModelPackManager(temp.newFolder(),OkHttpClient());val base=spec(server)
            for(spec in listOf(base.copy(id="../outside"),base.copy(version=".."),base.copy(artifacts=listOf(base.artifacts.single().copy(relativeFileName="../outside")))))
                assertTrue(runCatching{manager.downloadAndInstall(spec)}.isFailure)
            assertEquals(0,server.requestCount)
        }
    }
}
