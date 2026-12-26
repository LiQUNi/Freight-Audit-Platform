package com.example.freightaudit.security;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.provisioning.JdbcUserDetailsManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.ApplicationRunner;
import org.slf4j.LoggerFactory;

@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {
    public record Organization(String space,String role) {}
    @Bean BCryptPasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }
    @Bean UserDetailsService users(JdbcTemplate jdbc) {
        return username->jdbc.query("select password_hash,role,enabled from audit_login(?)",rs->{
            if(!rs.next()) throw new UsernameNotFoundException("用户不存在");
            return User.withUsername(username).password(rs.getString(1)).roles(rs.getString(2)).disabled(!rs.getBoolean(3)).build();
        },username);
    }
    @Bean ApplicationRunner seedUsers(JdbcTemplate jdbc,BCryptPasswordEncoder encoder,
            @Value("${audit.admin-password}") String admin,@Value("${audit.reviewer-password}") String reviewer,
            @Value("${audit.viewer-password}") String viewer,@Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.database-allow-owner:false}") boolean allowOwner,
            @Value("${audit.role:all}") String role) {
        return args->{
            if(!bootstrap&&!allowOwner)return;
            // Worker-only processes never seed accounts.
            if(!AuditRole.runsWebComponents(role))return;
            String[] names={"admin","reviewer","viewer"},passwords={admin,reviewer,viewer},roles={"ADMIN","REVIEWER","VIEWER"};
            for(int i=0;i<names.length;i++) {
                if(jdbc.queryForObject("select count(*) from app_user where username=?",Integer.class,names[i])>0) continue;
                if(passwords[i].isBlank()) {
                    if(i==0) throw new IllegalStateException("首次启动请设置 ADMIN_PASSWORD");
                    continue;
                }
                jdbc.update("insert into app_user(username,password_hash,role) values(?,?,?)",names[i],encoder.encode(passwords[i]),roles[i]);
            }
        };
    }
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
    SecurityFilterChain chain(HttpSecurity http,JdbcTemplate jdbc,@Value("${audit.role:all}") String role) throws Exception {
        if(AuditRole.isWorker(role)){
            return http.authorizeHttpRequests(auth->auth.anyRequest().denyAll()).build();
        }
        // 内部端点不带浏览器会话，由共享密钥签名自证；CSRF 令牌无法用于机器调用。
        http.csrf(csrf->csrf.ignoringRequestMatchers("/internal/**"));
        http.addFilterBefore(new org.springframework.web.filter.OncePerRequestFilter(){
            @Override protected void doFilterInternal(jakarta.servlet.http.HttpServletRequest req,
                    jakarta.servlet.http.HttpServletResponse res,jakarta.servlet.FilterChain chain)
                    throws java.io.IOException,jakarta.servlet.ServletException {
                var context=org.springframework.security.core.context.SecurityContextHolder.getContext();
                var auth=context.getAuthentication();
                if(auth!=null && auth.getPrincipal() instanceof UserDetails && auth.isAuthenticated()){
                    var roles=jdbc.queryForList("select role from app_user where username=? and enabled",String.class,auth.getName());
                    if(roles.isEmpty()||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("ROLE_"+roles.getFirst()))){
                        context.setAuthentication(null);
                        var session=req.getSession(false);
                        if(session!=null)session.invalidate();
                        res.sendError(403);
                        return;
                    }
                    var session=req.getSession(false);
                    if(session!=null && session.getAttribute("organization") instanceof String space){
                        var membership=jdbc.queryForList("select role from membership where space=? and username=?",String.class,space,auth.getName());
                        if(membership.isEmpty()){
                            session.invalidate();
                            res.sendError(403);
                            return;
                        }
                        String role=membership.getFirst();
                        var grants=org.springframework.security.core.authority.AuthorityUtils.createAuthorityList("ROLE_"+role);
                        if(role.equals("CASHIER")||role.equals("MANAGER"))grants.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_VIEWER"));
                        var scoped=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(auth.getPrincipal(),null,grants);
                        scoped.setDetails(new Organization(space,role));
                        var holder=org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
                        holder.setAuthentication(scoped);
                        org.springframework.security.core.context.SecurityContextHolder.setContext(holder);
                    }
                }
                chain.doFilter(req,res);
            }
        },org.springframework.security.web.access.intercept.AuthorizationFilter.class);
        return http.authorizeHttpRequests(auth->auth.requestMatchers("/health","/actuator/health","/css/**","/js/**","/login","/register","/error",
                "/internal/identity/verify","/internal/document-events").permitAll()
            .requestMatchers("/demo","/demo/register").authenticated()
            .requestMatchers("/admin","/admin/**","/actuator/**").hasRole("ADMIN").anyRequest().hasAnyRole("LOGISTICS","ADMIN","REVIEWER","VIEWER","OWNER"))
        .formLogin(form->form.loginPage("/login").defaultSuccessUrl("/",true)).httpBasic(basic->{})
            .logout(logout->logout.logoutSuccessUrl("/login?logout"))
            .build();
    }
}
