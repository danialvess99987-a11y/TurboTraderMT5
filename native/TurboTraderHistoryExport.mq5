// Read-only M5 history exporter. Attach as a Script to the exact broker symbol.
// Explicit fixed UTC offset of historical chart/server timestamps is required.
// For periods spanning a server DST change, use correctly offset separate periods.
#property script_show_inputs
input int BarsRequested=10000;
input int ServerUtcOffsetMinutes=9999;
void OnStart()
{
   if(BarsRequested<1 || BarsRequested>100000 || ServerUtcOffsetMinutes < -720 || ServerUtcOffsetMinutes > 840 || ServerUtcOffsetMinutes%5!=0)
   { Print("Specify valid bars and independently verified chart UTC offset"); return; }
   MqlRates rates[];
   ArraySetAsSeries(rates,false);
   int n=CopyRates(_Symbol,PERIOD_M5,1,BarsRequested,rates);
   if(n<=0){ Print("History not available: ",GetLastError()); return; }
   int f=FileOpen("TurboTrader_"+_Symbol+"_M5.csv",FILE_WRITE|FILE_CSV|FILE_ANSI,',',CP_UTF8);
   if(f==INVALID_HANDLE){ Print("File error: ",GetLastError()); return; }
   FileWrite(f,"symbol","time_utc_ms","open","high","low","close");
   for(int i=0;i<n;i++)
   {
      long utc=((long)rates[i].time-(long)ServerUtcOffsetMinutes*60)*1000;
      FileWrite(f,_Symbol,IntegerToString(utc),
         DoubleToString(rates[i].open,_Digits),DoubleToString(rates[i].high,_Digits),
         DoubleToString(rates[i].low,_Digits),DoubleToString(rates[i].close,_Digits));
   }
   FileClose(f);
   Print("Exported closed M5 bars: ",n,"; verify offset, symbol and source before importing.");
}
