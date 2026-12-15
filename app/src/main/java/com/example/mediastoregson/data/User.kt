package com.example.mediastoregson.data

import com.github.f4b6a3.uuid.UuidCreator
import com.google.gson.annotations.SerializedName

data class User(
    @SerializedName("id")
    val id: String = UuidCreator.getTimeOrdered().toString(),
    @SerializedName("name")
    val name: String,
    @SerializedName("email")
    val email: String
)
