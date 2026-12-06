package ge.natsilo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

@Component
class CatalogPhotos {
    private final Map<String,String> urls = new HashMap<>();

    CatalogPhotos() throws IOException {
        var resources=new PathMatchingResourcePatternResolver();
        var matches=resources.getResources("classpath*:/static/img/parts/*");
        java.util.Arrays.sort(matches,java.util.Comparator.comparing(item->String.valueOf(item.getFilename())));
        for(var file:matches){
            String filename=file.getFilename();
            if(filename==null || !filename.toLowerCase(Locale.ROOT).matches(".+\\.(png|jpe?g|webp|avif)"))continue;
            String basename=filename.substring(0,filename.lastIndexOf('.'));
            urls.putIfAbsent(key(basename),"/img/parts/"+UriUtils.encodePathSegment(filename,StandardCharsets.UTF_8));
        }
    }

    String url(String sku,String name){
        return urls.getOrDefault(key(sku),urls.get(key(name)));
    }

    private static String key(String value){
        return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\s_-]+"," ").strip();
    }
}