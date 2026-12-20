plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(21)
}

gradlePlugin {
    plugins {
        register("daftBoundaries") {
            id = "daft.boundaries"
            implementationClass = "fit.daft.buildlogic.DaftBoundariesPlugin"
        }
    }
}
