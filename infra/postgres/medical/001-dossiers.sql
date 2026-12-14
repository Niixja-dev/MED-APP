CREATE TABLE dossier_medical (
    patient_id text PRIMARY KEY,
    cree_le timestamptz NOT NULL DEFAULT now(),
    antecedents text NOT NULL DEFAULT '',
    allergies text NOT NULL DEFAULT ''
);

CREATE TABLE consultation (
    rendez_vous_id uuid PRIMARY KEY,
    patient_id text NOT NULL REFERENCES dossier_medical(patient_id),
    medecin_id text NOT NULL,
    diagnostic text NOT NULL,
    notes text NOT NULL,
    details jsonb NOT NULL DEFAULT '{}'::jsonb,
    cloturee_le timestamptz NOT NULL DEFAULT now(),
    ordonnance jsonb,
    ordonnance_pdf bytea,
    CHECK ((ordonnance IS NULL) = (ordonnance_pdf IS NULL))
);

CREATE INDEX consultation_patient_date ON consultation (patient_id, cloturee_le DESC);
