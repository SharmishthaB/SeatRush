package dev.seatrush.booking;

import java.util.List;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/** Orders that are still waiting, or that need a person. Counted in MySQL each time Prometheus asks. */
@Component
class OrderMetrics implements MeterBinder {

    private static final List<OrderStatus> SHOWN = List.of(OrderStatus.AUTHORIZING, OrderStatus.CONFIRMING,
            OrderStatus.CAPTURING, OrderStatus.CANCELLING, OrderStatus.CAPTURE_FAILED);

    private final OrderRepository orders;

    OrderMetrics(OrderRepository orders) {
        this.orders = orders;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (OrderStatus status : SHOWN) {
            Gauge.builder("seatrush.orders", orders, o -> o.countByStatus(status))
                    .tag("status", status.name()).register(registry);
        }
    }
}
