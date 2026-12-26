package com.example.freightaudit.security;

import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * V3-03-C：登录与每请求重验都委托 identity（Host 不再读取 app_user/audit_login/membership）。
 * 浏览器 Session/CSRF/Basic/表单登录保留在宿主；identity 不可达时用户动作 503，不降级放行。
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {
    /** 已验证空间：organizationRole 为空表示个人空间（space 为 identity 返回的个人空间）。 */
    public record Organization(String space,String role) {}

    /** 登录委托：密码只在 identity 内做 BCrypt 校验，宿主不取哈希、不缓存口令。 */
    @Bean AuthenticationProvider identityAuthenticationProvider(IdentityDirectory identity){
        return new AuthenticationProvider(){
            @Override public boolean supports(Class<?> authentication){
                return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
            }
            @Override public Authentication authenticate(Authentication authentication) throws AuthenticationException{
                String username=String.valueOf(authentication.getPrincipal());
                String password=authentication.getCredentials()==null?"":String.valueOf(authentication.getCredentials());
                IdentityDirectory.Resolved resolved;
                try{
                    resolved=identity.authenticate(username,password);
                }catch(IdentityDeniedException denied){
                    if("ACCOUNT_DISABLED".equals(denied.code()))throw new DisabledException("账号已停用");
                    throw new BadCredentialsException("用户名或密码错误");
                }catch(IdentityUnavailableException unavailable){
                    throw new InternalAuthenticationServiceException("身份服务不可用，请稍后重试",unavailable);
                }
                var authorities=AuthorityUtils.createAuthorityList("ROLE_"+resolved.platformRole());
                UserDetails principal=User.withUsername(username).password("").authorities(authorities).build();
                var result=UsernamePasswordAuthenticationToken.authenticated(principal,null,authorities);
                result.setDetails(new Organization(resolved.space(),null));
                return result;
            }
        };
    }

    // V3-03-D：删除宿主 seedUsers。账号只能由 identity 创建（注册页或目录 API），
    // 宿主不再直写 app_user，也不再接受 ADMIN_PASSWORD 等启动口令。

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
    SecurityFilterChain chain(HttpSecurity http,IdentityDirectory identity,@Value("${audit.role:all}") String role) throws Exception {
        if(AuditRole.isWorker(role)){
            return http.authorizeHttpRequests(auth->auth.anyRequest().denyAll()).build();
        }
        // 内部端点不带浏览器会话，由共享密钥签名自证；CSRF 令牌无法用于机器调用。
        http.csrf(csrf->csrf.ignoringRequestMatchers("/internal/**"));
        http.addFilterBefore(new IdentityRevalidationFilter(identity),
            org.springframework.security.web.access.intercept.AuthorizationFilter.class);
        return http.authorizeHttpRequests(auth->auth.requestMatchers("/health","/actuator/health","/css/**","/js/**","/login","/register","/error",
                "/internal/identity/verify","/internal/document-events").permitAll()
            .requestMatchers("/demo","/demo/register").authenticated()
            .requestMatchers("/admin","/admin/**","/actuator/**").hasRole("ADMIN").anyRequest().hasAnyRole("LOGISTICS","ADMIN","REVIEWER","VIEWER","OWNER"))
        .formLogin(form->form.loginPage("/login").defaultSuccessUrl("/",true).failureHandler(loginFailure()))
        .httpBasic(basic->basic.authenticationEntryPoint(basicEntryPoint()))
            .logout(logout->logout.logoutSuccessUrl("/login?logout"))
            .build();
    }

    /** 登录失败：身份服务不可用时返回 503（不冒称凭据错误），其余保持原失败页。 */
    private static AuthenticationFailureHandler loginFailure(){
        return (request,response,exception)->{
            if(unavailable(exception)){
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE,"身份服务不可用，请稍后重试");
                return;
            }
            response.sendRedirect(request.getContextPath()+"/login?error");
        };
    }
    private static org.springframework.security.web.AuthenticationEntryPoint basicEntryPoint(){
        var delegate=new BasicAuthenticationEntryPoint();
        delegate.setRealmName("freight-audit");
        return (request,response,exception)->{
            if(unavailable(exception)){
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE,"身份服务不可用，请稍后重试");
                return;
            }
            delegate.commence(request,response,exception);
        };
    }
    private static boolean unavailable(AuthenticationException exception){
        Throwable cause=exception;
        while(cause!=null){
            if(cause instanceof IdentityUnavailableException)return true;
            cause=cause.getCause();
        }
        return false;
    }

    /**
     * 每请求身份重验：调用 identity space/resolve 取得当前 space/角色/平台角色；
     * 拒绝→清会话 403；不可达→503；成功→重建权限并把已解析租户绑定到本请求线程（连接期不再查身份表）。
     */
    static final class IdentityRevalidationFilter extends org.springframework.web.filter.OncePerRequestFilter {
        private final IdentityDirectory identity;
        IdentityRevalidationFilter(IdentityDirectory identity){this.identity=identity;}
        @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
                throws IOException,jakarta.servlet.ServletException{
            var context=org.springframework.security.core.context.SecurityContextHolder.getContext();
            var auth=context.getAuthentication();
            boolean userSession=auth!=null&&auth.isAuthenticated()
                &&auth.getPrincipal() instanceof UserDetails
                &&!(auth instanceof AnonymousAuthenticationToken);
            if(!userSession){
                chain.doFilter(req,res);
                return;
            }
            var session=req.getSession(false);
            String selected=session!=null&&session.getAttribute("organization") instanceof String space&&!space.isBlank()?space:null;
            IdentityDirectory.Resolved resolved;
            try{
                resolved=selected==null
                    ?identity.resolve(auth.getName(),"PERSONAL",null,null)
                    :identity.resolve(auth.getName(),"ORGANIZATION",selected,null);
            }catch(IdentityUnavailableException unavailable){
                res.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE,"身份服务不可用，请稍后重试");
                return;
            }catch(IdentityDeniedException denied){
                org.springframework.security.core.context.SecurityContextHolder.clearContext();
                if(session!=null)session.invalidate();
                res.sendError(HttpServletResponse.SC_FORBIDDEN,"账号或工作空间权限已失效");
                return;
            }
            var grants=new java.util.ArrayList<org.springframework.security.core.GrantedAuthority>();
            if(resolved.organizationRole()!=null){
                grants.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+resolved.organizationRole()));
                if(resolved.organizationRole().equals("CASHIER")||resolved.organizationRole().equals("MANAGER"))
                    grants.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_VIEWER"));
            }else{
                // 个人空间：平台角色必须仍是当前会话的角色，否则按撤权处理（不静默提权）。
                boolean platformRolePresent=auth.getAuthorities().stream()
                    .anyMatch(a->a.getAuthority().equals("ROLE_"+resolved.platformRole()));
                if(!platformRolePresent){
                    org.springframework.security.core.context.SecurityContextHolder.clearContext();
                    if(session!=null)session.invalidate();
                    res.sendError(HttpServletResponse.SC_FORBIDDEN,"账号或工作空间权限已失效");
                    return;
                }
                grants.addAll(auth.getAuthorities());
            }
            var scoped=UsernamePasswordAuthenticationToken.authenticated(auth.getPrincipal(),null,grants);
            scoped.setDetails(new Organization(resolved.space(),resolved.organizationRole()));
            var holder=org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
            holder.setAuthentication(scoped);
            org.springframework.security.core.context.SecurityContextHolder.setContext(holder);
            try(var bound=IdentityContext.open(resolved.space(),auth.getName(),resolved.organizationRole())){
                chain.doFilter(req,res);
            }
        }
    }
}
