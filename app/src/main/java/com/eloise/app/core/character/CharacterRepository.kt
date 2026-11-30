package com.eloise.app.core.character

import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.ProviderSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.*
import java.util.UUID
import java.util.zip.*

@Serializable private data class CharacterPackage(val format:String="eloise.characters",val version:Int=1,val characters:List<CustomCharacter>)

/** Self-contained custom-only packages. Imported IDs and image names are always regenerated. */
class CharacterRepository(val directory:File,private val settings:ProviderSettingsStore,
    private val normalize:(ByteArray,Boolean)->ByteArray=CharacterImages::normalize) {
    private val lock=Mutex()
    fun image(name:String):File {
        require(Regex("[a-f0-9-]{36}[.]jpg").matches(name)){"角色图片引用无效"}
        return File(directory,name)
    }
    suspend fun save(oldId:String?,name:String,description:String,setting:String,voice:String,avatar:ByteArray?,background:ByteArray?):CustomCharacter = withContext(Dispatchers.IO) {lock.withLock {
        val config=settings.state.first()
        val old=oldId?.let{id->config.customCharacters.firstOrNull{it.id==id} ?: error("此角色不能编辑")}
        require(old!=null || config.customCharacters.size<50){"自定义角色最多 50 个"}
        val created=mutableListOf<File>();var committed=false
        fun store(bytes:ByteArray?,previous:String?,isAvatar:Boolean):String {
            if(bytes==null){val name=requireNotNull(previous){"请选择头像和背景"};require(image(name).isFile){"图片不可用，请重新上传"};return name}
            val file=image("${UUID.randomUUID()}.jpg");directory.mkdirs();created+=file
            file.writeBytes(normalize(bytes,isAvatar));return file.name
        }
        try {
            val role=CustomCharacter(old?.id ?: "custom_${UUID.randomUUID()}",name.trim(),description.trim(),setting.trim(),voice,
                store(avatar,old?.avatarFile,true),store(background,old?.backgroundFile,false)).validate()
            withContext(NonCancellable){settings.update{cur->
                if(old!=null)require(cur.customCharacters.any{it.id==old.id}){"角色已被删除"}
                require(old!=null || cur.customCharacters.size<50){"自定义角色最多 50 个"}
                cur.copy(customCharacters=cur.customCharacters.filterNot{it.id==role.id}+role)
            };committed=true}
            role
        }catch(t:Throwable){if(!committed)created.forEach{it.delete()};throw t}
    }}
    suspend fun delete(id:String)=withContext(Dispatchers.IO){lock.withLock {
        require(id.startsWith("custom_")){"内置角色不能删除"}
        settings.update{cur->cur.copy(customCharacters=cur.customCharacters.filterNot{it.id==id},
            selectedCompanionId=if(cur.selectedCompanionId==id)"eloise" else cur.selectedCompanionId)}
    }}
    /** Run at startup only, before editors exist. Only private generated JPEG names are eligible. */
    suspend fun pruneUnusedImages()=withContext(Dispatchers.IO){lock.withLock {
        val roles=settings.strictSnapshot().customCharacters
        roles.forEach{it.validate()}
        val used=roles.flatMap{listOf(it.avatarFile,it.backgroundFile)}.toSet()
        directory.listFiles().orEmpty().filter{it.isFile && Regex("[a-f0-9-]{36}[.]jpg").matches(it.name) && it.name !in used}.forEach{it.delete()}
        directory.listFiles().orEmpty().filter{it.isDirectory && it.name.startsWith("import-") && it.canonicalFile.parentFile==directory.canonicalFile}.forEach{it.deleteRecursively()}
    }}
    suspend fun export(output:OutputStream,ids:Set<String>?=null)=withContext(Dispatchers.IO){lock.withLock {
        val roles=settings.state.first().customCharacters.filter{ids==null || it.id in ids}
        require(roles.isNotEmpty()){"没有可导出的自定义角色"}
        roles.forEach{it.validate()}
        val files=roles.flatMap{listOf(it.avatarFile,it.backgroundFile)}.distinct()
        require(files.all{image(it).isFile && image(it).length() in 1..CharacterImages.MAX_BYTES.toLong()}){"角色图片不可用，请编辑后重新上传"}
        val manifest=EloiseJson.instance.encodeToString(CharacterPackage(characters=roles)).toByteArray()
        require(files.sumOf{image(it).length()}+manifest.size<=80L*1024*1024){"角色素材总计超过 80 MB，请分开导出"}
        ZipOutputStream(output).use{zip->
            zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest);zip.closeEntry()
            files.forEach{name->zip.putNextEntry(ZipEntry("images/$name"));image(name).inputStream().use{it.copyTo(zip)};zip.closeEntry()}
        }
    }}
    suspend fun import(input:InputStream):Int=withContext(Dispatchers.IO){lock.withLock {
        directory.mkdirs()
        val staging=java.nio.file.Files.createTempDirectory(directory.toPath(),"import-").toFile()
        try {
        val entries=mutableMapOf<String,File>();var total=0L
        ZipInputStream(input).use{zip->while(true){val entry=zip.nextEntry ?: break
            require(!entry.isDirectory && (entry.name=="manifest.json" || Regex("images/[a-f0-9-]{36}[.]jpg").matches(entry.name))){"角色包包含无效路径"}
            require(entry.name !in entries && entries.size<=100){"角色包包含重复或过多文件"}
            val bytes=CharacterImages.read(zip,if(entry.name=="manifest.json")4*1024*1024 else CharacterImages.MAX_BYTES)
            total+=bytes.size;require(total<=80L*1024*1024){"角色包解压后超过 80 MB"}
            val file=File(staging,entries.size.toString());file.writeBytes(bytes);entries[entry.name]=file;zip.closeEntry()
        }}
        val manifest=EloiseJson.instance.decodeFromString<CharacterPackage>(requireNotNull(entries.remove("manifest.json")){"角色包缺少清单"}.readText(Charsets.UTF_8))
        require(manifest.format=="eloise.characters" && manifest.version==1 && manifest.characters.isNotEmpty()){"不支持的角色包"}
        require(manifest.characters.size+settings.state.first().customCharacters.size<=50){"自定义角色最多 50 个"}
        manifest.characters.forEach{it.validate()}
        require(manifest.characters.map{it.id}.distinct().size==manifest.characters.size){"角色 ID 重复"}
        require(entries.keys==manifest.characters.flatMap{listOf("images/${it.avatarFile}","images/${it.backgroundFile}")}.toSet()){"角色包图片不完整"}
        val created=mutableListOf<File>();var committed=false
        try {
            directory.mkdirs()
            val roles=manifest.characters.map{role->
                fun store(name:String,avatar:Boolean):String {val target=image("${UUID.randomUUID()}.jpg");created+=target
                    target.writeBytes(normalize(entries.getValue("images/$name").readBytes(),avatar));return target.name}
                role.copy(id="custom_${UUID.randomUUID()}",avatarFile=store(role.avatarFile,true),backgroundFile=store(role.backgroundFile,false))
            }
            withContext(NonCancellable){settings.update{cur->require(cur.customCharacters.size+roles.size<=50);cur.copy(customCharacters=cur.customCharacters+roles)};committed=true}
            roles.size
        }catch(t:Throwable){if(!committed)created.forEach{it.delete()};throw t}
        }finally{staging.deleteRecursively()}
    }}
}
