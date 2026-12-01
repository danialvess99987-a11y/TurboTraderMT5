package com.turbotrader.app

/** Requested count is not a fill count. Lot cap is the aggregate cap, never per order. */
object OrderBatchPolicy {
    val choices=listOf(1,3,5)
    fun valid(count:Int)=count in choices
    fun normalized(count:Int)=if(valid(count))count else 3
    fun allows(lot:Double,count:Int,cap:Double)=valid(count)&&RiskEngine.withinLot(lot,count,cap)
    fun target(perOrder:Double,count:Int)=VisionGuard.basketLimit(perOrder,normalized(count))
}
