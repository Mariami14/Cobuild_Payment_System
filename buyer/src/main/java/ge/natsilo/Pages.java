package ge.natsilo;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import jakarta.servlet.http.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

@Controller
class Pages {
    private final Map<String,String> labels;
    Pages() throws IOException {
        var translations=new Properties();
        try(var stream=new ClassPathResource("messages_ka.properties").getInputStream()){
            translations.load(new InputStreamReader(stream,StandardCharsets.UTF_8));
        }
        labels=new TreeMap<>();translations.forEach((k,v)->labels.put(k.toString(),v.toString()));
    }
    @GetMapping({"/","/tasks","/orders","/balance","/profile","/demands","/chat","/chat/{id}"})
    String page(HttpServletRequest request,@PathVariable(required=false) String id,Model model) {
        String page=request.getServletPath().split("/",-1)[1];
        model.addAttribute("screen",page.isBlank()?"home":page);
        model.addAttribute("taskId",id);
        model.addAttribute("labels",labels);
        return "index";
    }
}

@Configuration
class LocalBrowserPolicy implements WebMvcConfigurer {
    @Override public void addInterceptors(InterceptorRegistry registry){
        registry.addInterceptor(new HandlerInterceptor(){
            @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler)throws IOException{
                String host=request.getServerName();
                boolean allowed=host.equals("localhost")||host.equals("127.0.0.1")||host.equals("[::1]");
                String site=request.getHeader("Sec-Fetch-Site");
                String origin=request.getHeader("Origin");
                String expected=request.getScheme()+"://"+request.getHeader("Host");
                if(!allowed || "cross-site".equals(site) || origin!=null&&!origin.equals(expected)){
                    response.sendError(403);return false;
                }
                return true;
            }
        }).addPathPatterns("/api/**");
    }
}