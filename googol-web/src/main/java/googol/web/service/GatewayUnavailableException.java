package googol.web.service;

/**
 * Lançada quando o servidor Web não consegue falar com a Gateway por RMI
 * (Gateway desligada, rede em baixo, nome errado no RMI registry...).
 * <p>
 * Os controllers apanham esta exceção e mostram uma mensagem ao utilizador
 * em vez de uma página de erro.
 */
public class GatewayUnavailableException extends RuntimeException {

    /** Cria a exceção com a mensagem a mostrar ao utilizador e a causa original. */
    public GatewayUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
