package com.liskovsoft.leanbackassistant.channels;
import java.util.*;
public class RecommendedPreviewRulesTest {
  static int n;
  static void check(boolean b){if(!b)throw new AssertionError("case "+n);n++;}
  static RecommendedPreviewRules.Card card(String id,String title,String host,long duration){
    return RecommendedPreviewRules.parse("https://www.youtube.com/watch?v="+id,title,"https://"+host+"/vi/"+id+"/hqdefault.jpg",duration);
  }
  public static void main(String[] args) {
    String id="abcdefghijk";
    check(card(id,"Video","i.ytimg.com",0)!=null);
    check(card(id,"", "i.ytimg.com",0)==null);
    check(card(id,"bad\nline","i.ytimg.com",0)==null);
    check(card(id,"Video","ytimg.com.evil.test",0)==null);
    check(card("short","Video","i.ytimg.com",0)==null);
    check(card(id,"Video","i.ytimg.com",-2)==null);
    check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id+"&x=1","Video","https://i.ytimg.com/vi/"+id+"/hqdefault.jpg",0)==null);
    check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id,"Video","https://i.ytimg.com/vi/abcdefghijx/hqdefault.jpg",0)==null);
    check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id,"Video","https://i.ytimg.com/vi/"+id+"/hqdefault.jpg?token=test",0)==null);
    check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id,"Video","https://i.ytimg.com/vi/"+id+"/hqdefault.jpg?sqp=abc&rs=xyz",-1)!=null);
    check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id,"Video","https://i.ytimg.com/vi/"+id+"/hqdefault.jpg?sqp=abc&rs=xyz",-1).thumbnail.endsWith("hqdefault.jpg"));
    for(String filename:Arrays.asList("random.jpg","HQDEFAULT.jpg","hqdefault.jpeg"))check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id,"Video","https://i.ytimg.com/vi/"+id+"/"+filename,0)==null);
    check(RecommendedPreviewRules.parse("https://youtube.com/watch?v="+id,"Video","https://i.ytimg.com/vi_webp/"+id+"/hq720.webp",0)!=null);
    List<RecommendedPreviewRules.Card> rows=new ArrayList<>();
    for(int i=0;i<8;i++)rows.add(card("abcdefghij"+i,"Video","i.ytimg.com",1234));
    rows.add(0,rows.get(0));
    check(RecommendedPreviewRules.fiveOrFour(rows).size()==5);
    check(new HashSet<>(RecommendedPreviewRules.fiveOrFour(rows).stream().map(c->c.id).collect(java.util.stream.Collectors.toList())).size()==5);
    check(RecommendedPreviewRules.fiveOrFour(rows.subList(1,5)).size()==4);
    check(RecommendedPreviewRules.fiveOrFour(rows.subList(0,4)).isEmpty());
    check(RecommendedPreviewRules.ownership("owner","owner","TYPE_PREVIEW","3",null)==1);
    check(RecommendedPreviewRules.ownership("owner","owner","TYPE_PREVIEW","3","recommended_channel_id")==1);
    check(RecommendedPreviewRules.ownership("owner","owner","TYPE_PREVIEW","3","history_channel_id")==-1);
    check(RecommendedPreviewRules.ownership("owner","owner","TYPE_PREVIEW","2","recommended_channel_id")==-1);
    check(RecommendedPreviewRules.ownership("owner","other","TYPE_PREVIEW","3",null)==0);
    check(RecommendedPreviewRules.ownership("owner","owner","TYPE_TUNER","3",null)==-1);
    check(RecommendedPreviewRules.ownership("owner","owner","TYPE_PREVIEW","2","history_channel_id")==0);
    check(!RecommendedPreviewRules.enabled(false,true,28,true));
    check(!RecommendedPreviewRules.enabled(true,false,28,true));
    check(!RecommendedPreviewRules.enabled(true,true,25,true));
    check(!RecommendedPreviewRules.enabled(true,true,28,false));
    check(RecommendedPreviewRules.enabled(true,true,28,true));
    System.out.println(n+" deterministic cases pass");
  }
}
