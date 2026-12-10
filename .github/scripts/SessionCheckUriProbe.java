import java.net.URI;

// 운영 배포 전 검사: GatewayAuthenticationConfiguration이 prod에서 허용하는 세션 확인 주소인지 확인한다.
// 조건을 바꾸면 SessionCheckUriConfigurationTest가 애플리케이션 검사와 결과가 같은지 확인한다.
// 사용: java .github/scripts/SessionCheckUriProbe.java "<주소>"  (허용 0, 거부 1)
public class SessionCheckUriProbe {

    public static void main(String[] args) {
        System.exit(args.length == 1 && allowed(args[0]) ? 0 : 1);
    }

    static boolean allowed(String value) {
        try {
            URI uri = new URI(value);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null) {
                return false;
            }
            // HTTP는 Compose의 Auth 서비스(auth-service:8080)만 허용한다.
            return "https".equals(uri.getScheme())
                    || "http".equals(uri.getScheme()) && "auth-service".equals(uri.getHost()) && uri.getPort() == 8080;
        } catch (Exception exception) {
            return false;
        }
    }
}
