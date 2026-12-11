package com.alroy.pointify.designer;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Pinned compact cursor encoder. Pure Java, bounded local input, no network or writes. */
final class WordPieceCursorHead {
    private static final int MAX_TOKENS = 96;
    private static final int UNKNOWN = 100;
    private static final String[] SPECIALS = {"[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]"};
    private final int n, dimensions, anchors;
    private final Map<String, Integer> vocab;
    private final float[] scales, anchorProjection;
    private final byte[] vectors;

    WordPieceCursorHead(InputStream source) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(source)))) {
            if (in.readInt()!=0x50393557) throw new IOException("invalid header");
            n=in.readInt(); dimensions=in.readInt(); anchors=in.readInt();
            if(n<104 || n>110_000 || dimensions<1 || dimensions>40 || anchors!=39) throw new IOException("invalid dimensions");
            vocab=new HashMap<>((int)(n/.75f)+1);
            for(int i=0;i<n;i++) {
                int len=in.readUnsignedShort();
                if(len<1 || len>384) throw new IOException("invalid token length");
                byte[] token=new byte[len]; in.readFully(token);
                String text=new String(token,StandardCharsets.UTF_8);
                if(!Arrays.equals(token,text.getBytes(StandardCharsets.UTF_8)) || vocab.put(text,i)!=null)
                    throw new IOException("invalid vocabulary");
            }
            int[] specialIds={0,100,101,102,103};
            for(int i=0;i<SPECIALS.length;i++)
                if(!Integer.valueOf(specialIds[i]).equals(vocab.get(SPECIALS[i]))) throw new IOException("invalid special token");
            scales=new float[n];
            for(int i=0;i<n;i++) {
                scales[i]=in.readFloat();
                if(!Float.isFinite(scales[i]) || scales[i]<0) throw new IOException("invalid scale");
            }
            vectors=new byte[n*dimensions];in.readFully(vectors);
            anchorProjection=new float[anchors*dimensions];
            for(int i=0;i<anchorProjection.length;i++) {
                anchorProjection[i]=in.readFloat();
                if(!Float.isFinite(anchorProjection[i]) || Math.abs(anchorProjection[i])>1.001f) throw new IOException("invalid anchor");
            }
            if(in.read()!=-1) throw new IOException("unexpected suffix");
        }
    }

    private static boolean isChinese(int cp) {
        return (cp>=0x4E00 && cp<=0x9FFF) || (cp>=0x3400 && cp<=0x4DBF) ||
            (cp>=0x20000 && cp<=0x2A6DF) || (cp>=0x2A700 && cp<=0x2B73F) ||
            (cp>=0x2B740 && cp<=0x2B81F) || (cp>=0x2B820 && cp<=0x2CEAF) ||
            (cp>=0xF900 && cp<=0xFAFF) || (cp>=0x2F800 && cp<=0x2FA1F);
    }
    private static boolean whitespace(int c) {
        return c==9 || c==10 || c==13 || c==0x85 || Character.isSpaceChar(c) || Character.isWhitespace(c) && c>=32;
    }
    private static boolean punctuation(int cp) {
        if ((cp>=33&&cp<=47)||(cp>=58&&cp<=64)||(cp>=91&&cp<=96)||(cp>=123&&cp<=126)) return true;
        int cat=Character.getType(cp);
        return cat==Character.CONNECTOR_PUNCTUATION || cat==Character.DASH_PUNCTUATION ||
            cat==Character.START_PUNCTUATION || cat==Character.END_PUNCTUATION ||
            cat==Character.INITIAL_QUOTE_PUNCTUATION || cat==Character.FINAL_QUOTE_PUNCTUATION ||
            cat==Character.OTHER_PUNCTUATION;
    }

    private static String normalizeSegment(String s) {
        StringBuilder cleaned=new StringBuilder();
        s.codePoints().forEach(cp -> {
            int cat=Character.getType(cp);
            if(whitespace(cp)) cleaned.append(' ');
            else if(cp!=0 && cp!=0xfffd && cat!=Character.CONTROL && cat!=Character.FORMAT) {
                if(isChinese(cp)) cleaned.append(' ').appendCodePoint(cp).append(' ');
                else cleaned.appendCodePoint(cp);
            }
        });
        String nfd=Normalizer.normalize(cleaned,Normalizer.Form.NFD);
        StringBuilder plain=new StringBuilder();
        nfd.codePoints().filter(cp->Character.getType(cp)!=Character.NON_SPACING_MARK).forEach(plain::appendCodePoint);
        return plain.toString().toLowerCase(Locale.ROOT);
    }

    private int tokenizeWord(String word,int[] ids,int count) {
        if(word.isEmpty() || count>=ids.length) return count;
        int[] codepoints=word.codePoints().toArray();
        if(codepoints.length>100) {ids[count]=UNKNOWN; return count+1;}
        int[] found=new int[100]; int len=0;
        for(int start=0; start<codepoints.length;) {
            int token=-1,end=codepoints.length;
            for(;end>start;end--) {
                String value=(start==0?"":"##")+new String(codepoints,start,end-start);
                Integer id=vocab.get(value);
                if(id!=null) {token=id;break;}
            }
            if(token<0) {
                ids[count]=UNKNOWN;return count+1;
            }
            found[len++]=token;start=end;
        }
        for(int i=0;i<len && count<ids.length;i++) {
            int token=found[i];
            if(token!=0 && token!=101 && token!=102 && token!=103) ids[count++]=token;
        }
        return count;
    }

    private int tokenizeSegment(String segment,int[] ids,int count) {
        String text=normalizeSegment(segment);
        int start=0;
        for(int i=0;i<text.length() && count<ids.length;) {
            int cp=text.codePointAt(i), width=Character.charCount(cp);
            if(whitespace(cp) || punctuation(cp)) {
                count=tokenizeWord(text.substring(start,i),ids,count);
                if(punctuation(cp)) count=tokenizeWord(text.substring(i,i+width),ids,count);
                start=i+width;
            }
            i+=width;
        }
        return tokenizeWord(text.substring(start),ids,count);
    }

    int[] tokenize(String s) {
        if(s==null || s.length()>512) return new int[0];
        int[] ids=new int[MAX_TOKENS]; int count=0,start=0;
        // BERT's added special tokens are recognized before normalization.
        while(start<s.length() && count<ids.length) {
            int found=-1,at=s.length();
            for(int i=0;i<SPECIALS.length;i++) {
                int next=s.indexOf(SPECIALS[i],start);
                if(next>=0 && next<at) {at=next;found=i;}
            }
            count=tokenizeSegment(s.substring(start,at),ids,count);
            if(found<0) break;
            if(found==1 && count<ids.length) ids[count++]=UNKNOWN;
            start=at+SPECIALS[found].length();
        }
        return Arrays.copyOf(ids,count);
    }

    float[] scores(int[] tokens) {
        if(tokens.length>MAX_TOKENS) throw new IllegalArgumentException("too many tokens");
        float[] vector=new float[dimensions], out=new float[anchors];
        for(int id:tokens) {
            if(id<0 || id>=n) throw new IllegalArgumentException("invalid token");
            for(int i=0;i<dimensions;i++) vector[i]+=vectors[id*dimensions+i]*scales[id];
        }
        double norm=0;
        for(float x:vector) norm+=(double)x*x;
        if(norm<=0 || !Double.isFinite(norm)) return out;
        double scale=1/Math.sqrt(norm);
        for(int k=0;k<anchors;k++) {
            double sum=0;
            for(int i=0;i<dimensions;i++) sum+=vector[i]*anchorProjection[k*dimensions+i];
            out[k]=(float)(sum*scale);
        }
        return out;
    }

}
