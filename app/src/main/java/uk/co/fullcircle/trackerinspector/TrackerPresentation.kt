package uk.co.fullcircle.trackerinspector

internal object TrackerPresentation {
    data class Icon(val id:String,val label:String,val glyph:String)
    val icons=listOf(
        Icon("tag","Tracker","🏷️"), Icon("keys","Keys","🔑"), Icon("wallet","Wallet","👛"),
        Icon("bag","Bag","🎒"), Icon("luggage","Luggage","🧳"), Icon("bike","Bicycle","🚲"),
        Icon("car","Car","🚗"), Icon("remote","Remote","🎮"), Icon("pet","Pet belongings","🐾"),
        Icon("other","Other item","📦")
    )
    fun icon(id:String)=icons.firstOrNull { it.id==id } ?: icons.first()
    fun move(ids:List<String>,id:String,direction:Int):List<String> {
        val from=ids.indexOf(id)
        if(from<0 || direction !in listOf(-1,1) || from+direction !in ids.indices) return ids
        return ids.toMutableList().apply { add(from+direction,removeAt(from)) }
    }
    fun appearance(saved:String?,legacyDark:Boolean?):String =
        if(saved in listOf("system","light","dark")) saved!! else when(legacyDark) {
            true -> "dark"; false -> "light"; null -> "system"
        }
}
