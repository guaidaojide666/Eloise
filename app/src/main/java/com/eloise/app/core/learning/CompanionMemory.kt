package com.eloise.app.core.learning

import com.eloise.app.core.serialization.Hashing

object CompanionMemory {
    private val scoped=Regex("r_[a-f0-9]{32}_[a-f0-9]{64}")
    fun prefix(role:String)="r_${Hashing.sha256Hex(role).take(32)}_"
    fun id(role:String,original:String)=prefix(role)+Hashing.sha256Hex(original)
    fun tagged(id:String)=scoped.matches(id)
    fun belongs(id:String,role:String,legacyOwner:String)=if(tagged(id))id.startsWith(prefix(role)) else role==legacyOwner
}
