-- OAuth 로그인 복구(테스트 웹 test.easyselect.kr 이 OAuth 로 로그인한다). 정의는 옛 V1__baseline 그대로.
CREATE TABLE public.oauth_states (
    state character varying(64) NOT NULL,
    invite_token character varying(255),
    expires_at timestamp(6) with time zone NOT NULL,
    created_at timestamp(6) with time zone,
    updated_at timestamp(6) with time zone,
    version bigint DEFAULT 0 NOT NULL
);

ALTER TABLE ONLY public.oauth_states
    ADD CONSTRAINT oauth_states_pkey PRIMARY KEY (state);

CREATE INDEX idx_oauth_states_expires_at ON public.oauth_states USING btree (expires_at);
