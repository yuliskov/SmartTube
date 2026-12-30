package com.liskovsoft.leanbackassistant.channels;
import java.net.URI;
import java.util.*;
import java.util.regex.*;
final class RecommendedPreviewRules {
  private static final Pattern ID=Pattern.compile("[A-Za-z0-9_-]{11}");
  private static final Pattern VIDEO=Pattern.compile("^v=([A-Za-z0-9_-]{11})$");
  private static final Pattern IMAGE=Pattern.compile("^/vi(?:_webp)?/([A-Za-z0-9_-]{11})/(?:[0-3]|default|mqdefault|hqdefault|sddefault|maxresdefault|hq720)\\.(?:jpg|webp)$");
  static boolean enabled(boolean service,boolean optIn,int api,boolean provider){return service&&optIn&&api>=26&&provider;}
  /** 1 exact own recommended channel; -1 conflicting own identity; 0 unrelated. */
  static int ownership(String requested,String owner,String type,String internal,String system){
    if(requested==null||!requested.equals(owner))return 0;
    boolean i="3".equals(internal),k="recommended_channel_id".equals(system);
    if(!i&&!k)return 0;
    return i&&"TYPE_PREVIEW".equals(type)&&(system==null||system.isEmpty()||k)?1:-1;
  }
  static final class Card {
    final String id,title,thumbnail; final int duration;
    Card(String id,String title,String thumbnail,int duration){this.id=id;this.title=title;this.thumbnail=thumbnail;this.duration=duration;}
  }
  static Card parse(String video,String title,String image,long duration) {
    if(video==null||title==null||image==null||video.length()>160||image.length()>2048||duration< -1||duration>Integer.MAX_VALUE)return null;
    String label=title.trim();
    if(label.length()==0||label.length()>220||hasControl(title))return null;
    try{
      URI v=URI.create(video),i=URI.create(image);
      if(!safe(v)||!safe(i)||!"https".equals(v.getScheme())||!"/watch".equals(v.getRawPath())||!Arrays.asList("www.youtube.com","youtube.com","m.youtube.com").contains(v.getHost())
        ||!"https".equals(i.getScheme())||!Arrays.asList("i.ytimg.com","img.youtube.com").contains(i.getHost())||!safePublicImageQuery(i.getRawQuery()))return null;
      Matcher vm=VIDEO.matcher(v.getRawQuery()==null?"":v.getRawQuery()),im=IMAGE.matcher(i.getRawPath()==null?"":i.getRawPath());
      if(!vm.matches()||!im.matches()||!vm.group(1).equals(im.group(1)))return null;
      return new Card(vm.group(1),label,"https://"+i.getHost()+i.getRawPath(),(int)Math.max(duration,0));
    }catch(IllegalArgumentException ex){return null;}
  }
  private static boolean hasControl(String text){for(int n=0;n<text.length();n++){if(Character.isISOControl(text.charAt(n))||(text.charAt(n)>=0x202A&&text.charAt(n)<=0x202E)||(text.charAt(n)>=0x2066&&text.charAt(n)<=0x2069))return true;}return false;}
  private static boolean safePublicImageQuery(String q){if(q==null)return true;if(q.length()>1200)return false;Set<String> seen=new HashSet<>();for(String p:q.split("&",-1)){int eq=p.indexOf("=");if(eq<1)return false;String k=p.substring(0,eq),val=p.substring(eq+1);if(!("sqp".equals(k)||"rs".equals(k))||!seen.add(k)||!val.matches("[A-Za-z0-9_=%-]{1,1000}"))return false;}return true;}
  private static boolean safe(URI uri){return uri.isAbsolute()&&uri.getHost()!=null&&uri.getUserInfo()==null&&uri.getPort()==-1&&uri.getRawFragment()==null;}
  static List<Card> fiveOrFour(List<Card> rows){
    Map<String,Card> unique=new LinkedHashMap<>();
    if(rows!=null)for(Card c:rows){if(c!=null&&ID.matcher(c.id).matches())unique.putIfAbsent(c.id,c);if(unique.size()>=5)break;}
    if(unique.size()<4)return Collections.emptyList();
    return new ArrayList<>(unique.values());
  }
}
