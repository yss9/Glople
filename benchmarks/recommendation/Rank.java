import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.function.*;
import proj.travien.service.KeywordMask;

class Rank {
    static final long SEED = 20261210;
    static final LocalDate AS_OF = LocalDate.of(2026,12,10), BIRTH = LocalDate.of(1995,6,15);
    record Person(int id, LocalDate birth, String gender, String mbti, String detail) {}
    record Place(int id, String info, KeywordMask.Mask mask) {}
    record Hit(int id, double score) {}
    static final Comparator<Hit> USERS = Comparator.comparingDouble(Hit::score).thenComparingInt(Hit::id).reversed();
    static final Comparator<Hit> PLACES = Comparator.comparingDouble(Hit::score).reversed().thenComparingInt(Hit::id);
    static final List<String> WORDS=KeywordMask.keywords(), QUERY=List.of(WORDS.get(0),WORDS.get(62),WORDS.get(63),WORDS.get(64),WORDS.get(93));
    static final KeywordMask.Mask MASK=KeywordMask.fromKeywords(QUERY);
    static final double[] TARGET=vector(BIRTH,"M","INFP");
    static List<Person> people(int n, boolean skew) {
        Random r=new Random(SEED);
        var out=new ArrayList<Person>(n);
        for(int i=1;i<=n;i++) {
            var b=BIRTH.plusDays(r.nextInt(18261)-9130);
            String g=r.nextBoolean()?"M":"F", m=""+"EI".charAt(r.nextInt(2))+"SN".charAt(r.nextInt(2))
                    +"TF".charAt(r.nextInt(2))+"JP".charAt(r.nextInt(2));
            if(skew && i%5!=0){b=BIRTH;g="M";m="INFP";}
            out.add(new Person(i,b,g,m,"route-"+i+"-"+"x".repeat(160)));
        }
        return out;
    }
    static List<Place> places(int n,boolean skew){
        Random r=new Random(SEED+1);var out=new ArrayList<Place>(n);
        for(int i=1;i<=n;i++){
            var words=new ArrayList<String>();
            for(int j=0;j<8;j++)words.add(WORDS.get(r.nextInt(WORDS.size())));
            if(skew && i%5!=0)words.addAll(QUERY);
            String info=String.join(" / ",words);
            out.add(new Place(i,info,KeywordMask.fromDescription(info)));
        }
        return out;
    }
    static double[] vector(LocalDate b,String g,String m){
        return new double[]{Period.between(b,AS_OF).getYears()/100.0,g.equalsIgnoreCase("M")?0:1,
                m.charAt(0)=='E'?0:1,m.charAt(1)=='S'?0:1,m.charAt(2)=='T'?0:1,m.charAt(3)=='J'?0:1};
    }
    static double cosine(double[] a,double[] b){
        double dot=0,ma=0,mb=0;
        for(int i=0;i<a.length;i++){dot+=a[i]*b[i];ma+=Math.pow(a[i],2);mb+=Math.pow(b[i],2);}
        ma=Math.sqrt(ma);mb=Math.sqrt(mb);return ma==0||mb==0?0:dot/(ma*mb);
    }
    static Hit userHit(Person p){return new Hit(p.id,cosine(TARGET,vector(p.birth,p.gender,p.mbti)));}
    static boolean eligible(Person p){return p.gender.equals("M")&&!p.birth.isBefore(BIRTH.minusYears(5))&&!p.birth.isAfter(BIRTH.plusYears(5));}
    static int kw(Place p,boolean mask){
        if(mask)return Long.bitCount(p.mask.low()&MASK.low())+Long.bitCount(p.mask.high()&MASK.high());
        int s=0;for(String w:QUERY)if(p.info.contains(w))s++;return s;
    }
    static void offer(PriorityQueue<Hit> q,Hit h,int k,Comparator<Hit> cmp){
        if(q.size()<k)q.offer(h);
        else if(cmp.compare(h,q.peek())<0){q.poll();q.offer(h);}
    }
    static List<Hit> top(List<Hit> in,int k,boolean heap,Comparator<Hit> cmp){
        if(!heap){var all=new ArrayList<>(in);all.sort(cmp);return new ArrayList<>(all.subList(0,Math.min(k,all.size())));}
        var q=new PriorityQueue<Hit>(k,cmp.reversed());for(var h:in)offer(q,h,k,cmp);
        var out=new ArrayList<>(q);out.sort(cmp);return out;
    }
    static List<Hit> kwTop(List<Place> ps,int k,boolean mask){
        var hits=new ArrayList<Hit>();for(var p:ps){int s=kw(p,mask);if(s>0)hits.add(new Hit(p.id,s));}
        return top(hits,k,false,PLACES);
    }
    static void must(boolean b,String msg){if(!b)throw new AssertionError(msg);}
    static volatile Object sink;
    static void timed(PrintWriter w,String path,int n,int k,String dist,String v,int i,Supplier<?> f){
        long t=System.nanoTime();sink=f.get();long dt=System.nanoTime()-t;
        if(i>=0)w.printf(Locale.ROOT,"%s,%d,%d,%s,%s,%d,%d%n",path,n,k,dist,v,i,dt);
    }
    static void edges(PrintWriter w){
        must(WORDS.size()==94,"dictionary");
        for(int i=0;i<94;i++){
            var m=KeywordMask.fromKeywords(List.of(WORDS.get(i)));
            must(m.low()==(i<63?1L<<i:0)&&m.high()==(i<63?0:1L<<(i-63)),"position "+i);
            w.printf("onehot-%d,%d,%d,pass%n",i,m.low(),m.high());
        }
        must(KeywordMask.fromKeywords(Arrays.asList(null," ", "not-in-v1")).isEmpty(),"unknown");
        must(KeywordMask.fromKeywords(List.of(QUERY.get(0),QUERY.get(0))).equals(KeywordMask.fromKeywords(QUERY.subList(0,1))),"duplicates");
        must(KeywordMask.fromKeywords(WORDS).equals(new KeywordMask.Mask(Long.MAX_VALUE,(1L<<31)-1)),"unused");
        must(KeywordMask.fromDescription("부산").low()!=KeywordMask.fromKoreanDescription("부산").low(),"substring divergence");
        must(top(List.of(),12,true,USERS).isEmpty(),"empty candidate");
        must(top(List.of(new Hit(1,0),new Hit(2,0)),5,true,USERS).get(0).id()==2,"id tie");
        must(cosine(new double[]{0},new double[]{1})==0,"zero norm");
        must(((1L<<31)&KeywordMask.fromKeywords(WORDS).high())==0,"append pos 94");
        w.println("unknown-duplicate-unused-domestic-emptyCandidate-tie-zeroNorm-append94,0,0,pass");
    }
    public static void main(String[] args)throws Exception{
        int rep=Integer.parseInt(args[0]);Path dir=Path.of(args[1]);
        try(var w=new PrintWriter(Files.newBufferedWriter(dir.resolve("micro-"+rep+".csv")));
            var reg=new PrintWriter(Files.newBufferedWriter(dir.resolve("contracts-"+rep+".csv")));
            var edge=new PrintWriter(Files.newBufferedWriter(dir.resolve("edges-"+rep+".csv")))){
            w.println("path,n,k,distribution,variant,iteration,ns");
            reg.println("path,n,k,distribution,candidates,alternative_candidates,overlap_k,top_duplicate_scores,equivalent");
            edge.println("case,low,high,status");edges(edge);
            for(int n:new int[]{100,1000,10000,50000,100000})for(boolean skew:new boolean[]{false,true}){
                if(skew&&n!=10000)continue;
                String d=skew?"skew":"uniform";var ps=people(n,skew);var hits=ps.stream().map(Rank::userHit).toList();
                var elig=ps.stream().filter(Rank::eligible).map(Rank::userHit).toList();
                for(int k:new int[]{5,12,21,50,100}){
                    var base=top(hits,k,false,USERS);var cut=top(elig,k,true,USERS);
                    must(base.equals(top(hits,k,true,USERS)),"A1");must(cut.equals(top(elig,k,false,USERS)),"A3");
                    reg.printf("people,%d,%d,%s,%d,%d,%d,%d,true%n",n,k,d,n,elig.size(),base.stream().filter(cut::contains).count(),base.size()-base.stream().map(Hit::score).distinct().count());
                    for(int i=-3;i<5;i++){
                        for(int off=0;off<2;off++){
                            boolean heap=Math.floorMod(rep+i+off,2)==0;
                            timed(w,"people",n,k,d,heap?"heap":"sort",i,()->top(hits,k,heap,USERS));
                        }
                        if(k==12)timed(w,"people",n,k,d,"score_all",i,()->ps.stream().map(Rank::userHit).toList());
                    }
                }
                w.flush();reg.flush();
            }
            for(int n:new int[]{100,1000,5000,10000})for(boolean skew:new boolean[]{false,true}){
                if(skew&&n!=5000)continue;
                String d=skew?"skew":"uniform";var ps=places(n,skew);
                for(var p:ps)must(kw(p,false)==kw(p,true),"keyword score");
                for(int k:new int[]{5,21,50}){
                    var base=kwTop(ps,k,false);must(base.equals(kwTop(ps,k,true)),"keyword top");
                    reg.printf("places,%d,%d,%s,%d,%d,%d,%d,true%n",n,k,d,n,n,base.size(),base.size()-base.stream().map(Hit::score).distinct().count());
                    for(int i=-3;i<5;i++)for(int off=0;off<2;off++){
                        boolean mask=Math.floorMod(rep+i+off,2)==0;
                        timed(w,"places",n,k,d,mask?"mask":"text",i,()->kwTop(ps,k,mask));
                    }
                }
                w.flush();reg.flush();
            }
        }
    }
}
