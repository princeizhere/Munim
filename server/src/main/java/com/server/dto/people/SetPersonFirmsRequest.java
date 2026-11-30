package com.server.dto.people;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/** The full list of firms a person may open. An empty list removes all access. */
@Data
public class SetPersonFirmsRequest {

    @NotNull
    private List<@Valid FirmAssignment> firms;
}
