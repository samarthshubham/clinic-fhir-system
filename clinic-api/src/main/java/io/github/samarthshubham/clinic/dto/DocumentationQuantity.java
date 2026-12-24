package io.github.samarthshubham.clinic.dto;

import java.math.BigDecimal;

public record DocumentationQuantity(BigDecimal value, String unit, String system, String code) {}
