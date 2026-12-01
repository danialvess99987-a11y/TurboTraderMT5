// Read-only Expert Advisor. No trading functions. Requires official desktop MT5.
// Add gateway HTTPS URL to Tools > Options > Expert Advisors > Allow WebRequest.
// Set independently verified server chart UTC offset; pause/reconfigure at DST changes.
#property strict
input string GatewayBase="https://YOUR-PRIVATE-TAILNET-HOST.ts.net";
input string HistoryWriteToken="";
input string SymbolsCsv="XAUUSDm,XAGUSDm,USOILm,BTCUSDm,ETHBTCm,EURUSDm,USDJPYm,GBPUSDm";
input int ServerUtcOffsetMinutes=9999;
input int BarsRequested=1500;
string symbols[];
datetime sent[];
int OnInit()
{
   if(StringFind(GatewayBase,"https://")!=0 || StringLen(HistoryWriteToken)<32 ||
      ServerUtcOffsetMinutes < -720 || ServerUtcOffsetMinutes > 840 || ServerUtcOffsetMinutes%5!=0 ||
      BarsRequested<750 || BarsRequested>1500) return INIT_PARAMETERS_INCORRECT;
   int n=StringSplit(SymbolsCsv,',',symbols);
   if(n<1 || n>8) return INIT_PARAMETERS_INCORRECT;
   ArrayResize(sent,n); ArrayInitialize(sent,0);
   EventSetTimer(30);
   return INIT_SUCCEEDED;
}
void OnDeinit(const int reason){ EventKillTimer(); }
void OnTimer()
{
   for(int j=0;j<ArraySize(symbols);j++)
   {
      string sym=symbols[j];
      StringTrimLeft(sym);StringTrimRight(sym);
      if(!SymbolSelect(sym,true))continue;
      datetime closed=iTime(sym,PERIOD_M5,1);
      if(closed<=0 || closed<=sent[j])continue;
      MqlRates rates[];
      ArraySetAsSeries(rates,false);
      int n=CopyRates(sym,PERIOD_M5,1,BarsRequested,rates);
      if(n<750 || rates[n-1].time!=closed)continue;
      int digits=(int)SymbolInfoInteger(sym,SYMBOL_DIGITS);
      string csv="symbol,time_utc_ms,open,high,low,close\n";
      for(int i=0;i<n;i++)
      {
         long utc=((long)rates[i].time-(long)ServerUtcOffsetMinutes*60)*1000;
         csv+=sym+","+IntegerToString(utc)+","+DoubleToString(rates[i].open,digits)+","+
            DoubleToString(rates[i].high,digits)+","+DoubleToString(rates[i].low,digits)+","+
            DoubleToString(rates[i].close,digits)+"\n";
      }
      string upper=sym;StringToUpper(upper);
      char payload[],response[];
      string response_headers;
      int copied=StringToCharArray(csv,payload,0,WHOLE_ARRAY,CP_UTF8);
      if(copied<2)continue;
      ArrayResize(payload,copied-1);
      string headers="Authorization: Bearer "+HistoryWriteToken+"\r\nContent-Type: text/csv\r\n";
      int code=WebRequest("POST",GatewayBase+"/v1/history/"+upper,headers,8000,payload,response,response_headers);
      if(code==200){sent[j]=closed;Print("History synced: ",sym," ",n);}
      else Print("History pending: ",sym," HTTP ",code);
   }
}
