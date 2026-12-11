package googol.web;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Ponto de entrada do servidor Web do Googol (Meta 2).
 * <p>
 * Arranca o Spring Boot, que cria os controllers, os services (ligação RMI à
 * Gateway, GitHub e IA) e o servidor WebSocket das estatísticas, e serve o
 * site por HTTPS no porto 8443 (configuração em application.properties).
 */
@SpringBootApplication
public class GoogolWebApplication {

	public static void main(String[] args) {
		SpringApplication.run(GoogolWebApplication.class, args);
	}

}
