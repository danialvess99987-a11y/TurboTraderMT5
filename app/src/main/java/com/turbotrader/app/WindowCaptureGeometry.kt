package com.turbotrader.app

/** Pure geometry: preserve display coordinates; never stretch cropped pixels or invent covered data. */
object WindowCaptureGeometry {
    data class Placement(val fullDisplay:Boolean,val x:Int,val y:Int)
    fun useWindowCapture(sdk:Int,multiple:Boolean,w:Int,h:Int,displayW:Int,displayH:Int):Boolean =
        sdk>=34 && !multiple && displayW>0 && displayH>0 &&
            w.toLong()*100>=displayW.toLong()*85 && h.toLong()*100>=displayH.toLong()*75

    fun placement(isolated:Boolean,bw:Int,bh:Int,dw:Int,dh:Int,x:Int,y:Int,ww:Int,wh:Int):Placement? {
        if(bw<=0||bh<=0||dw<=0||dh<=0) return null
        if(bw==dw&&bh==dh) return Placement(true,0,0)
        if(!isolated||bw!=ww||bh!=wh||x<0||y<0||x.toLong()+ww>dw||y.toLong()+wh>dh) return null
        return Placement(false,x,y)
    }
}
