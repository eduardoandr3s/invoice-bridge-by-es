package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.Provider;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("bridge.delivery.http")
record HttpProviders(@DefaultValue("1s") Duration connectTimeout,
                     @DefaultValue("3s") Duration responseTimeout,
                     @DefaultValue("64KB") DataSize maxResponseSize,
                     @DefaultValue("false") boolean allowPlaintext,
                     @DefaultValue Map<Provider, Destination> providers) {

    record Destination(String url, String token) {
        @Override
        public String toString() {
            return "Destination[oculto]";
        }

        URI uri() {
            return URI.create(url);
        }
    }

    HttpProviders {
        if (!connectTimeout.isPositive() || !responseTimeout.isPositive()) {
            throw new IllegalArgumentException("Los plazos de entrega deben ser positivos");
        }
        if (maxResponseSize.toBytes() < 1 || maxResponseSize.toBytes() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("El tamaño máximo de respuesta no es válido");
        }
        for (var provider : Provider.values()) {
            check(provider, providers.get(provider), allowPlaintext);
        }
        providers = Map.copyOf(providers);
    }

    // Los mensajes identifican el alias sin repetir la URL ni la credencial.
    private static void check(Provider provider, Destination destination, boolean allowPlaintext) {
        if (destination == null || destination.url() == null || destination.token() == null) {
            throw new IllegalArgumentException("Falta el destino o la credencial de " + provider);
        }
        if (!destination.token().matches("[\\x21-\\x7e]+")) {
            throw new IllegalArgumentException("La credencial de " + provider + " no es válida");
        }
        URI uri;
        try {
            uri = destination.uri();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("El destino de " + provider + " no es una URL válida");
        }
        if (uri.getHost() == null || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("El destino de " + provider + " no es una URL válida");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())
                && !(allowPlaintext && "http".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalArgumentException("El destino de " + provider + " debe usar HTTPS");
        }
    }
}
