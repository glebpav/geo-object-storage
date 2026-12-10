package com.diploma.storagepolicy.application.usecase;

import com.diploma.storagepolicy.application.service.CalculationResult;
import com.diploma.storagepolicy.domain.model.Scenario;

public interface CalculationUseCase {

    CalculationResult calculate(Scenario scenario);
}
