# Anime no Homedroid + Shinokai

O Homedroid instala e inicia o módulo `Anime` por padrão na primeira execução do servidor. Ele serve uma página de busca e reprodução usando a API Shinokai. O módulo fica na porta `8097` e pode ser aberto na TV, no celular ou no navegador usando o IP do telefone.

Não é necessário baixar os vídeos para o telefone. A página recebe o link do vídeo pela API e o reproduz diretamente no player do navegador.

## Arquivo

O arquivo `docs/integrations/jellyfinService_homedroid.js` é opcional e serve somente para um `WatchPage.jsx` externo. O módulo padrão usa diretamente a camada Shinokai incluída em `app/src/main/assets/anime/anime.js`.

## Configuração

Depois de importar o serviço, configure o endereço do Jellyfin antes de chamar as funções:

```js
import {
  configurarJellyfin,
  buscarAnimePorNome,
  carregarEpisodiosPaginados,
  obterLinkPlay
} from './jellyfinService_homedroid.js'

configurarJellyfin({
  // No próprio celular: http://127.0.0.1:8096
  // Em outro dispositivo da rede: http://IP_DO_CELULAR:8096
  url: 'http://192.168.1.50:8096',
  username: 'seu-usuario-jellyfin',
  password: 'sua-senha-jellyfin'
})
```

O Jellyfin do Homedroid usa a porta `8096` por padrão. O celular que executa o site precisa conseguir acessar esse endereço. Se o site estiver hospedado em outro dispositivo, `127.0.0.1` aponta para esse outro dispositivo, não para o celular do Homedroid.

Também é possível autenticar com um token:

```js
configurarJellyfin({
  url: 'http://192.168.1.50:8096',
  apiKey: 'SEU_TOKEN_DO_JELLYFIN'
})
```

O módulo busca o anime, lista os episódios e chama o endpoint de reprodução, sem passar pelo Jellyfin.

## Observação

O script original tinha uma referência a `ACCESS_PASSWORD`, embora a constante declarada fosse `AES_KEY_B64`. Essa parte não é usada no adaptador Jellyfin, pois a autenticação agora é feita pelo próprio Jellyfin.
