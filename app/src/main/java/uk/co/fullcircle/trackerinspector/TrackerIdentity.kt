package uk.co.fullcircle.trackerinspector

internal object TrackerIdentity {
    private val mac = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
    private val manufacturerId = Regex("gif:0105:[0-9A-F]{12}")
    fun addressValid(address:String) = mac.matches(address)
    fun idValid(id:String,address:String) = manufacturerId.matches(id) ||
        (addressValid(address) && id == "address:"+address)
    fun candidate(name:String, hasService:Boolean, connectable:Boolean, payload:ByteArray?, address:String):String? {
        if(!name.startsWith("GIF") || !hasService || !connectable || !addressValid(address)) return null
        return if(payload?.size==11) "gif:0105:"+payload.take(6).joinToString("") { "%02X".format(it.toInt() and 255) }
        else "address:"+address
    }
    fun fresh(age:Long, advertisedName:String, expectedName:String) = age in 0..25_000 && advertisedName==expectedName
}
